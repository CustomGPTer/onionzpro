#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
"""Fails if any DEX in the APK refers to an R8 helper stub that no DEX in the APK defines.

A referenced but missing helper crashes the app the first time that code runs
(NoClassDefFoundError), which is how 1.2.2 and earlier closed when the browser started.
"""
import re
import struct
import sys
import zipfile

HELPER = re.compile(r".*\$\$ExternalSynthetic(ApiModelOutline|Outline|Backport\w*)\d+;$")


def strings(dex):
    count, offset = struct.unpack_from("<II", dex, 0x38)
    for i in range(count):
        at = struct.unpack_from("<I", dex, offset + 4 * i)[0]
        while dex[at] & 128:
            at += 1
        at += 1
        yield dex[at:dex.index(0, at)].decode("utf-8", "replace")


def types(dex):
    names = list(strings(dex))
    count, offset = struct.unpack_from("<II", dex, 0x40)
    return [names[struct.unpack_from("<I", dex, offset + 4 * i)[0]] for i in range(count)]


def defined(dex):
    all_types = types(dex)
    count, offset = struct.unpack_from("<II", dex, 0x60)
    return {all_types[struct.unpack_from("<I", dex, offset + 32 * i)[0]] for i in range(count)}


with zipfile.ZipFile(sys.argv[1]) as apk:
    dexes = [apk.read(n) for n in apk.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
have = set().union(*(defined(d) for d in dexes))
missing = sorted({t for d in dexes for t in types(d) if HELPER.match(t)} - have)
if missing:
    print("FAIL missing R8 helper classes:")
    for t in missing:
        print("  " + t)
    sys.exit(1)
print("PASS every referenced R8 helper class is packaged")
