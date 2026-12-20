// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro.engine;
import java.io.*;import android.content.Context;
/** Profiles are separate from the encrypted index and discarded on every cold start. */
final class BrowserFiles {
 static File parent(Context c){return new File(c.getNoBackupFilesDir(),"private-browser");}
 static void cleanStale(Context c)throws IOException {File p=parent(c);if(p.exists())erase(p);if(!p.mkdirs())throw new IOException("Could not prepare private browser storage");}
 static void erase(File f)throws IOException {if(!java.nio.file.Files.isSymbolicLink(f.toPath())&&f.isDirectory()){File[] list=f.listFiles();if(list==null)throw new IOException("Could not inspect stale browser storage");for(File child:list)erase(child);}if(!f.delete())throw new IOException("Could not remove stale browser storage");}
}
