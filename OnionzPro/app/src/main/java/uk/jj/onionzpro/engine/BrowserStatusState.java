// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;
/** A later progress callback must never hide a terminal startup failure. */
final class BrowserStatusState {
 private String current="Preparing private Tor browser",failure="";
 void update(String text){if(failure.isEmpty())current=text;}
 void fail(String text){if(failure.isEmpty()){failure=text;current=text;}}
 String text(){return current;}
 String failure(){return failure;}
}
