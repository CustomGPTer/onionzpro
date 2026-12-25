# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Build Onionz Pro from the Gradle shell and pinned Tor Browser components."""
import hashlib
import lzma
import os
import re
from pathlib import Path
import shutil
import struct
import subprocess
import zipfile
from compose_resources import join_tables
from engine_resources import overlay

ROOT = Path(__file__).resolve().parents[1]
ARCH = os.environ.get("ONIONZ_ENGINE_ARCH", "aarch64")
PINS = {
    "aarch64": "3d451868886e53a6443605b2cee6f782c61c84343b023f9ef0eb9220a1adc00a",
    "x86_64": "ba74e4847c8aafc4b5755b21295727d27496677bbb315409ddecdb1f7eaf70f2",
}
ABI = {"aarch64": "arm64-v8a", "x86_64": "x86_64"}
VERSION = "1.2.5"
VERSION_CODE = 16
RELEASE_CERTIFICATE = "547c1ae842ecae5008e2c4068199cf9291421dff8b574d5a12945c1c26856a13"


def engine_input(arch):
    from urllib.request import urlopen
    name = f"tor-browser-android-{arch}-16.0.4.apk"
    bundled = ROOT / "vendor" / name
    if bundled.is_file() and digest(bundled) == PINS[arch]:
        return bundled
    inputs = ROOT / "build" / "engine-inputs"
    inputs.mkdir(parents=True, exist_ok=True)
    target = inputs / name
    if target.is_file() and digest(target) == PINS[arch]:
        return target
    candidate = target.with_suffix(".download")
    for origin in ("https://dist.torproject.org/torbrowser", "https://archive.torproject.org/tor-package-archive/torbrowser",
                   "https://mirror.freedif.org/TorProject/dist/torbrowser"):
        try:
            with urlopen(f"{origin}/16.0.4/{name}", timeout=40) as response, candidate.open("wb") as output:
                shutil.copyfileobj(response, output)
            if digest(candidate) != PINS[arch]:
                raise ValueError("The Tor Browser input did not match its verified digest")
            candidate.replace(target)
            return target
        except (OSError, ValueError):
            candidate.unlink(missing_ok=True)
    raise SystemExit(f"Could not obtain the independently verified Tor Browser engine input {name}.")


def run(*args, **kwargs):
    subprocess.run([str(arg) for arg in args], check=True, cwd=ROOT, **kwargs)


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def verify_release_signature(java, apksigner, apk):
    result = subprocess.check_output([str(java), "-jar", str(apksigner), "verify",
                                      "--verbose", "--print-certs", str(apk)], text=True, cwd=ROOT)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", result, re.MULTILINE)
    if signers != [RELEASE_CERTIFICATE] or "Verified using v3 scheme (APK Signature Scheme v3): true" not in result:
        raise SystemExit("The APK was not signed by the original Onionz Pro release certificate.")
    return result


def sdk_directory():
    local = ROOT / "local.properties"
    if os.environ.get("ANDROID_HOME"):
        return Path(os.environ["ANDROID_HOME"]).resolve()
    if local.exists():
        for line in local.read_text().splitlines():
            if line.startswith("sdk.dir="):
                return Path(line.split("=", 1)[1]).expanduser().resolve()
    raise SystemExit("Set ANDROID_HOME or configure the Android SDK in local.properties.")


def dex_classes(dex):
    strings, types = struct.unpack_from("<I4xI", dex, 60)
    count, classes = struct.unpack_from("<II", dex, 96)
    for idx in range(count):
        type_index = struct.unpack_from("<I", dex, classes + 32 * idx)[0]
        string_index = struct.unpack_from("<I", dex, types + 4 * type_index)[0]
        offset = struct.unpack_from("<I", dex, strings + 4 * string_index)[0]
        while dex[offset] & 128:
            offset += 1
        offset += 1
        yield dex[offset:dex.index(0, offset)].decode("ascii")


def compiled_dex(archive):
    return sorted(name for name in archive.namelist() if name.startswith("classes") and name.endswith(".dex"))


# R8 places shared helper stubs (API outlines, code outlines, backports) under whichever class first needed them,
# so stripped namespaces can hold helpers that kept engine code still calls (for example Process.isIsolated on
# Android 9 and later). Those stubs only call Android and Java, so they always stay.
SHARED_HELPER = re.compile(r".*\$\$ExternalSynthetic(ApiModelOutline|Outline|Backport\w*)\d+;$")


def excluded(descriptor):
    if SHARED_HELPER.match(descriptor):
        return False
    return descriptor.startswith((
        "Lcom/google/firebase/", "Lcom/google/android/gms/", "Lcom/google/android/datatransport/",
        "Lcom/google/ads/", "Lorg/mozilla/fenix/", "Lcom/google/android/play/core/",
        "Lorg/mozilla/telemetry/sentry/", "Lio/sentry/"
    ))


def add_checked(target, name, content, method=zipfile.ZIP_DEFLATED):
    if name in target.NameToInfo:
        raise ValueError("Duplicated APK entry: " + name)
    target.writestr(name, content, compress_type=method)


def assemble():
    if ARCH not in PINS:
        raise SystemExit("Unknown Tor engine ABI")
    engine = engine_input(ARCH)
    shell = ROOT / "app/build/outputs/apk/release/app-release-unsigned.apk"
    toolchain = sdk_directory() / "build-tools/36.0.0"
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin/java") if java_home else "java"
    javac = str(Path(java_home) / "bin/javac") if java_home else "javac"
    output = ROOT / "build" / "onionzpro" / ARCH
    output.mkdir(parents=True, exist_ok=True)
    work = output / "work"
    work.mkdir(exist_ok=True)
    classpath = os.pathsep.join(str(ROOT / "scripts/tools" / name)
                                for name in ("asm.jar", "dexlib2.jar", "guava.jar"))
    run(javac, "-cp", classpath, "-d", work, ROOT / "scripts/TorEngineTools.java")
    runtime = os.pathsep.join((str(work), classpath))
    unaligned = work / "unaligned.apk"
    with zipfile.ZipFile(engine) as upstream, zipfile.ZipFile(shell) as app:
        # The app's own Kotlin, jsoup and annotation classes move to a private package, so the engine keeps
        # its separately optimised copies and neither side calls methods the other copy does not have.
        app_dex = work / "app-dex"
        shutil.rmtree(app_dex, ignore_errors=True)
        run(java, "-Xmx2g", "-cp", runtime, "TorEngineTools", "relocate", shell, app_dex)
        app_dex_files = [f.read_bytes() for f in sorted(app_dex.glob("classes*.dex"),
                                                        key=lambda f: int(f.stem[7:] or 1))]
        own = {item for dex in app_dex_files for item in dex_classes(dex)}
        unwanted = {item for name in compiled_dex(upstream) for item in dex_classes(upstream.read(name)) if excluded(item)}
        exclude = work / "exclusions.txt"
        exclude.write_text("\n".join(sorted(own | unwanted)) + "\n")
        engine_dex = work / "engine-dex"
        engine_dex.mkdir(exist_ok=True)
        stamp = work / "engine-inputs.sha256"
        expected = hashlib.sha256(exclude.read_bytes() + (ROOT / "scripts/TorEngineTools.java").read_bytes() +
                                  PINS[ARCH].encode()).hexdigest()
        if not stamp.exists() or stamp.read_text() != expected or len(list(engine_dex.glob("*.dex"))) != 3:
            run(java, "-Xmx2g", "-cp", runtime, "TorEngineTools", "filter", engine, exclude, engine_dex)
            stamp.write_text(expected)
        omni = lzma.decompress(upstream.read("assets/omni.ja.xz"))
        if hashlib.sha256(omni).hexdigest() != upstream.read("assets/omni.ja.sha256").decode().strip():
            raise ValueError("Tor Browser resource archive verification failed")
        with zipfile.ZipFile(unaligned, "w") as target:
            resource_paths = {
                name: "res/onionz/" + name.removeprefix("res/")
                for name in app.namelist() if name.startswith("res/") and not name.endswith("/")
            }
            add_checked(target, "AndroidManifest.xml", app.read("AndroidManifest.xml"))
            add_checked(target, "resources.arsc", join_tables(
                upstream.read("resources.arsc"), app.read("resources.arsc"),
                {old.encode(): new.encode() for old, new in resource_paths.items()}), zipfile.ZIP_STORED)
            add_checked(target, "assets/omni.ja", overlay(omni, upstream.namelist()), zipfile.ZIP_STORED)
            for name in upstream.namelist():
                if name.startswith(("res/", f"lib/{ABI[ARCH]}/", "assets/common/", "assets/extensions/",
                                    "assets/geckoview")) and not name.endswith("/"):
                    add_checked(target, name, upstream.read(name))
            for name in app.namelist():
                if name.startswith(("res/", "assets/")) and not name.endswith("/"):
                    add_checked(target, resource_paths.get(name, name), app.read(name))
                elif name.startswith("META-INF/") and not name.endswith((".RSA", ".SF", "/")):
                    add_checked(target, name, app.read(name))
            dex_files = [f.read_bytes() for f in sorted(engine_dex.glob("classes*.dex"))]
            dex_files.extend(app_dex_files)
            known = set()
            for index, dex in enumerate(dex_files, 1):
                classes = set(dex_classes(dex))
                if classes & known:
                    raise ValueError("Multiple definitions in assembled APK")
                known.update(classes)
                add_checked(target, "classes.dex" if index == 1 else f"classes{index}.dex", dex)
            if any(excluded(item) for item in known):
                raise ValueError("An app or telemetry class re-entered the package")
    aligned = work / "aligned.apk"
    run(toolchain / "zipalign", "-f", "-P", "16", "4", unaligned, aligned)
    run(toolchain / "zipalign", "-c", "-P", "16", "4", aligned)
    destination = output / f"OnionzPro_{VERSION}_{ABI[ARCH]}.apk"
    signing = os.environ.get("ONIONZ_RELEASE_SIGNING_DIR")
    if signing:
        directory = Path(signing).resolve()
        keystore = directory / "onionzpro-release.jks"
        store_password = directory / "store.pass"
        key_password = directory / "key.pass"
        if not all(path.is_file() for path in (keystore, store_password, key_password)):
            raise SystemExit("Supply the original keystore and password files. The build never creates a signing key.")
        signed = work / "verified-signed.apk"
        run(java, "-jar", toolchain / "lib/apksigner.jar", "sign",
            "--ks", keystore, "--ks-key-alias", "onionzpro-release",
            "--ks-pass", "file:" + str(store_password), "--key-pass", "file:" + str(key_password),
            "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
            "--out", signed, aligned)
        print(verify_release_signature(java, toolchain / "lib/apksigner.jar", signed))
        os.replace(signed, destination)
    else:
        destination = output / f"OnionzPro_{VERSION}_{ABI[ARCH]}_unsigned.apk"
        shutil.copyfile(aligned, destination)
    print(f"Built {destination.name}   SHA-256 {digest(destination)}")


if __name__ == "__main__":
    assemble()
