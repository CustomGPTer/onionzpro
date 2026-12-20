// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

tasks.register<Exec>("assembleRelease") {
    group = "build"
    description = "Build the signed Onionz Pro APK with the pinned Tor engine"
    dependsOn(":app:assembleRelease")
    commandLine("python3", "scripts/assemble.py")
}
