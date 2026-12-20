# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Check the assembled APK's public surface, packaged engine, and release signature."""
import hashlib
import json
import lzma
import re
import subprocess
import sys
from pathlib import Path
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root / "scripts"))
from assemble import ABI, PINS, VERSION, VERSION_CODE, compiled_dex, dex_classes, engine_input, excluded, sdk_directory, verify_release_signature
from engine_resources import overlay

apk = Path(sys.argv[1]).resolve()
tools = sdk_directory() / "build-tools/36.0.0"
java = Path(__import__("os").environ.get("JAVA_HOME", "")) / "bin/java"
java = java if java.is_file() else "java"


def run(*command):
    return subprocess.check_output([str(x) for x in command], text=True)


def require(value, detail):
    if not value:
        raise AssertionError(detail)


signature = verify_release_signature(java, tools / "lib/apksigner.jar", apk)
print(next(line for line in signature.splitlines() if "certificate SHA-256 digest" in line))
run(tools / "zipalign", "-c", "-P", "16", "4", apk)
permissions = run(tools / "aapt2", "dump", "permissions", apk)
badging = run(tools / "aapt2", "dump", "badging", apk)
require(f"versionCode='{VERSION_CODE}' versionName='{VERSION}'" in badging, "Unexpected release version")
require(re.search(r"(?im)^(min)?sdkVersion:'30'$", badging) and "targetSdkVersion:'36'" in badging,
        "Unexpected SDK range")
resources = run(tools / "aapt2", "dump", "resources", apk)
for name in ("crawl_pages_slider", "crawl_delay_slider", "crawl_storage_slider", "crawl_memory_slider",
             "crawl_unlimited_pages", "crawl_unlimited_storage", "browser_starter", "set_password"):
    require(f"string/{name}" in resources, "A release control is missing: " + name)
icon = re.search(r"resource 0x80[0-9a-f]{6} mipmap/onionz_pro\n([^\n]*(?:\n\s+\([^\n]+)*)", resources)
require(icon is not None and re.search(r"\(anydpi(?:-v26)?\) \(file\)", icon[1]) and "(anydpi-v33) (file)" in icon[1],
        "The base or Android 13 launcher icon configuration is missing")
found = set(re.findall(r"'([^']+)'", permissions))
require(found == {
    "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.USE_BIOMETRIC",
    "android.permission.RECEIVE_BOOT_COMPLETED"
}, f"Unexpected permissions: {sorted(found)}")
manifest = run(tools / "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", apk)
manifest_lines = manifest.splitlines()
require('package="uk.jj.onionzpro"' in manifest, "Wrong application package")
require(re.search(r"android:extractNativeLibs.*=true", manifest), "Tor executables are not installed")
require(re.search(r"android:allowBackup.*=false", manifest), "Android backup not disabled")
backup = re.search(r"resource (0x80[0-9a-f]{6}) xml/data_extraction_rules\n\s+\(\) \(file\) (\S+)", resources)
require(backup is not None and re.search(r"android:dataExtractionRules.*@" + backup[1], manifest),
        "Signed manifest is missing the data extraction rules")
backup_xml = run(tools / "aapt2", "dump", "xmltree", "--file", backup[2], apk)
domains = {"root", "file", "database", "sharedpref", "external",
           "device_root", "device_file", "device_database", "device_sharedpref"}
for section in ("cloud-backup", "device-transfer"):
    rules = re.search(r"E: " + section + r"\b[^\n]*\n((?:\s{8,}[^\n]+\n?)+)", backup_xml)
    require(rules is not None and set(re.findall(r'A: domain="([^"]+)"', rules[1])) == domains and
            len(re.findall(r'A: path="\."', rules[1])) == len(domains),
            "A storage domain can escape " + section + " exclusions")
require(re.search(r"android:usesCleartextTraffic.*=false", manifest), "Direct platform cleartext disabled flag missing")
exported = [line for line in manifest_lines if re.search(r"android:exported.*=true", line)]
require(len(exported) == 2, "Unexpected public Android components")
job = re.search(r"E: service[^\n]*\n((?:[ \t]+A:[^\n]+\n)+)", manifest[manifest.rfind("E: service", 0,
                 manifest.index("uk.jj.onionzpro.DiscoveryJob")):])
require(job is not None and "uk.jj.onionzpro.DiscoveryJob" in job[1] and
        "android.permission.BIND_JOB_SERVICE" in job[1], "Unprotected discovery job")
filters = []
for line in manifest_lines:
    if re.search(r"E: intent-filter", line):
        filters.append([])
    if filters and ('TORUS_APP' in line or 'android.intent.' in line):
        filters[-1].append(line)
require(len(filters) == 2 and len(filters[0]) == 2 and len(filters[1]) == 1 and "TORUS_APP" in filters[1][0],
        "The Torus discovery tag must have its own filter")
require("android.intent.action.SEND" not in manifest and "android.intent.action.VIEW" not in manifest and
        sum("E: provider" in line for line in manifest_lines) == 1 and
        "androidx.startup.InitializationProvider" in manifest and
        "androidx.lifecycle.ProcessLifecycleInitializer" in manifest and
        not re.search(r"android:grantUriPermissions.*=true", manifest),
        "An external app integration is exposed")
isolated = [line for line in manifest_lines if re.search(r"android:isolatedProcess.*=true", line)]
require(len(isolated) >= 8, "Gecko content processes lack isolated services")
with ZipFile(apk) as package:
    require(package.testzip() is None, "Invalid APK ZIP entries")
    arch = next(key for key, abi in ABI.items() if f"lib/{abi}/libTor.so" in package.namelist())
    upstream_path = engine_input(arch)
    require(hashlib.sha256(upstream_path.read_bytes()).hexdigest() == PINS[arch], "Engine APK pin mismatch")
    with ZipFile(upstream_path) as upstream:
        for name in package.namelist():
            if name.startswith("lib/"):
                require(package.read(name) == upstream.read(name), "Native engine bytes changed")
        original = lzma.decompress(upstream.read("assets/omni.ja.xz"))
        require(hashlib.sha256(original).hexdigest() == upstream.read("assets/omni.ja.sha256").decode().strip(),
                "Upstream engine resource pin mismatch")
        require(package.read("assets/omni.ja") == overlay(original, upstream.namelist()),
                "Engine resources differ from the verified overlay")
    require(package.getinfo("assets/omni.ja").compress_type == 0, "Engine archive must support direct access")
    for name in ("browser-prefs.json", "onion-guard/manifest.json", "onion-guard/background.js",
                 "onion-guard/policy.js", "pinyin.tsv", "Unihan-license.txt"):
        require(package.read("assets/" + name) == (root / "app/src/main/assets" / name).read_bytes(),
                "Packaged asset differs from the audited source: " + name)
    preferences = json.loads(package.read("assets/browser-prefs.json"))
    for name in ("browser.ml.enable", "browser.ml.chat.enabled", "browser.ml.linkPreview.enabled",
                 "toolkit.telemetry.enabled", "toolkit.telemetry.unified",
                 "datareporting.healthreport.uploadEnabled", "datareporting.policy.dataSubmissionEnabled"):
        require(preferences.get(name) is False, "An upstream feature or reporting path is enabled: " + name)
    for name in ("browser.ml.modelHubRootUrl", "toolkit.telemetry.server"):
        require(preferences.get(name) == "", "An unused network endpoint is enabled: " + name)
    all_classes = set()
    for name in compiled_dex(package):
        classes = set(dex_classes(package.read(name)))
        require(not all_classes.intersection(classes), "Duplicate DEX classes")
        all_classes.update(classes)
    require(not any(excluded(item) for item in all_classes), "A removed framework appears in DEX")
    for name in ("MainActivity", "DiscoveryCrawler", "DiscoveryJob", "EncryptedArchiveIndex", "CrawlPreferences",
                 "LockStrengthKt", "NetworkGuard"):
        require(f"Luk/jj/onionzpro/{name};" in all_classes, "Application class missing: " + name)
    require("Lorg/mozilla/geckoview/GeckoView;" in all_classes, "Engine entry point missing")
    require("Landroidx/startup/InitializationProvider;" in all_classes and
            "Landroidx/lifecycle/ProcessLifecycleInitializer;" in all_classes,
            "Gecko lifecycle startup support missing")
    require(not any(name.endswith((".jks", ".p12", ".pass")) for name in package.namelist()), "Signing secret in APK")
print("PASS signed package, SDK permissions, launcher/discovery surface, isolated process declarations, engine pins and app/engine DEX")
