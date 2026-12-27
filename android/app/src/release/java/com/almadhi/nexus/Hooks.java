package com.almadhi.nexus;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.webkit.WebResourceResponse;

/** Test hooks — empty in the real app. The test build has its own copy (src/debug) that points to a test database. */
final class Hooks {
    static void start(Activity a, Intent i) { }
    static WebResourceResponse intercept(Activity a, Uri u) { return null; }
    static boolean print(Activity a, PrintDocumentAdapter ad, PrintAttributes at, String job) { return false; }
    static String token(String u) { return u; }
    static String db(String u) { return u; }
    static String site(String u) { return u; }
    static void log(String s) { }
}
