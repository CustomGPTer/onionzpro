// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;
/** SDK-supplied identity/environment, never webpage-supplied fields. */
final class GuardIdentity {
 static boolean trusted(String channel,String id,boolean builtIn,boolean extensionEnvironment){return "onionz_guard".equals(channel)&&"onion-guard@onionzpro.local".equals(id)&&builtIn&&extensionEnvironment;}
}
