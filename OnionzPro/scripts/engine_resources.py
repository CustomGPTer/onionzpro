# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Apply the app's narrow resource overlay to the verified upstream engine."""

import hashlib
import io
import re
import zipfile

ACTOR = "moz-src/toolkit/modules/TorAndroidIntegration.sys.mjs"
NOTICE = "chrome/toolkit/content/global/license.html"
UNSHIPPED_NOTICE_ROW = "cfa9545aa0a5f4c5015bf20e851b1394f993f4239090e91d46537ea97d7367b2"


def replace_once(source, old, new):
    if source.count(old) != 1:
        raise ValueError("The pinned engine overlay no longer matches")
    return source.replace(old, new)


def scoped_notice(source, members):
    lines = source.splitlines(keepends=True)
    matches = [line for line in lines if hashlib.sha256(line.strip()).hexdigest() == UNSHIPPED_NOTICE_ROW]
    if len(matches) != 1:
        raise ValueError("The expected component inventory entry is missing")
    path = re.fullmatch(rb"<li><code>([^<>]+)</code></li>", matches[0].strip())
    if not path:
        raise ValueError("The scoped notice must retain all licence text")
    filename = path[1].decode().rsplit("/", 1)[-1]
    if any(member.rsplit("/", 1)[-1] == filename for member in members):
        raise ValueError("The component inventory entry applies to shipped code")
    return b"".join(line for line in lines if line != matches[0])


def overlay(raw, package_names):
    output = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as initial, zipfile.ZipFile(output, "w") as result:
        notice = scoped_notice(initial.read(NOTICE), list(package_names) + initial.namelist())
        actor = initial.read(ACTOR)
        actor = b"let onionzBootstrap = null;\n" + actor
        actor = replace_once(
            actor,
            b'bootstrapCancel:"GeckoView:Tor:BootstrapCancel",',
            b'bootstrapCancel:"GeckoView:Tor:BootstrapCancel",'
            b'onionzSuspend:"GeckoView:Onionz:Suspend",onionzResume:"GeckoView:Onionz:Resume",',
        )
        actor = replace_once(
            actor,
            b"case ListenedEvents.bootstrapCancel:",
            b"""
case ListenedEvents.onionzResume:
  if (lazy.TorConnect.stageName === "Bootstrapped") {
    await (await lazy.TorProviderBuilder.build()).connect();
  } else if (!onionzBootstrap) {
    onionzBootstrap = lazy.TorConnect.beginBootstrapping().finally(() => { onionzBootstrap = null; });
    onionzBootstrap.catch(error => logger.error("Tor bootstrap failed", error));
  }
  break;
case ListenedEvents.onionzSuspend:
  if (onionzBootstrap) {
    const running = onionzBootstrap;
    lazy.TorConnect.cancelBootstrapping();
    await running.catch(() => {});
  }
  if (lazy.TorProviderBuilder.currentState() === "Running") {
    await (await lazy.TorProviderBuilder.build()).stopBootstrap();
  }
  break;
case ListenedEvents.bootstrapCancel:""",
        )
        for item in initial.infolist():
            content = actor if item.filename == ACTOR else notice if item.filename == NOTICE else initial.read(item)
            result.writestr(item, content)
    return output.getvalue()
