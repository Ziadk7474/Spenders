package com.almadhi.nexus;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.print.PdfFile;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.util.Log;
import android.webkit.WebResourceResponse;

import java.io.File;

/** TEST BUILD ONLY: everything goes to a test database on the test machine (127.0.0.1), never to the real one. */
final class Hooks {
    static void start(Activity a, Intent i) { }
    static WebResourceResponse intercept(Activity a, Uri u) {
        try {
            String p = String.valueOf(u.getPath());
            if ("www.gstatic.com".equals(u.getHost()) && u.getQueryParameter("real") == null && (p.endsWith("/firebase-auth.js") || p.endsWith("/firebase-database.js")))
                return WebStore.resp("text/javascript", a.getAssets().open("emu/" + u.getLastPathSegment()));
        } catch (Exception e) { Log.w("nexus", "hook", e); }
        return null;
    }
    static boolean print(Activity a, PrintDocumentAdapter ad, PrintAttributes at, String job) {
        if (!new File(a.getFilesDir(), "pdfmode").exists()) return false;
        PdfFile.write(ad, at, new File(a.getExternalFilesDir(null), "print-" + System.currentTimeMillis() + ".pdf")); return true;
    }
    static String token(String u) { return u.replace("https://", "http://127.0.0.1:9099/"); }
    static String db(String u) { return u.replaceFirst("https://([^./]+)[^/]*/", "http://127.0.0.1:9000/") + "?ns=al-madhi-ledger-default-rtdb"; }
    static String site(String u) { return u.replace("https://ziadk7474.github.io/", "http://127.0.0.1:8099/"); }
    static void log(String s) { Log.i("nexus-test", s); }
}
