package com.almadhi.nexus;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

/** Android's own print screen (printer or "Save as PDF") for invoices, statements, vouchers, quotations. */
final class Printer {
    private static WebView keep;   /* must stay alive while the print screen is open */

    /* a second, unseen page behind the app: it needs a real size on the screen, or fonts and pictures never load */
    static void html(MainActivity a, String html, String title, JSONObject page, Bridge.Reply r) {
        WebView w = new WebView(a); drop(); keep = w;
        w.getSettings().setJavaScriptEnabled(true); w.getSettings().setTextZoom(100);   /* scripts were taken out by am-native.js; only used below to ask "are the fonts ready?" */
        w.setWebViewClient(new WebViewClient() {
            boolean done;
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest q) { return MainActivity.store.serve(q.getUrl()); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest q) { return true; }
            @Override public void onPageFinished(WebView v, String u) { if (!done) { done = true; ready(v, 0); } }
            private void ready(WebView v, int n) {
                if (v != keep) { r.fail("error", "print was replaced"); return; }
                v.evaluateJavascript("!!document.fonts&&document.fonts.status==='loaded'&&[].every.call(document.images,function(i){return i.complete})", x -> {
                    if (n < 2 || (!"true".equals(x) && n < 30)) v.postDelayed(() -> ready(v, n + 1), 120);
                    else { page(a, v, title, page, a::printed); r.ok(true); }
                });
            }
        });
        a.behind(w);
        w.loadDataWithBaseURL(WebStore.START, html, "text/html", "utf-8", null);
    }
    private static void drop() { WebView w = keep; keep = null; if (w != null) { if (w.getParent() != null) ((android.view.ViewGroup) w.getParent()).removeView(w); w.destroy(); } }

    static void page(Activity a, WebView w, String title, JSONObject page, Runnable end) {
        String job = title == null || title.trim().isEmpty() ? "am. nexus" : title.trim();
        PrintDocumentAdapter in = w.createPrintDocumentAdapter(job);
        PrintDocumentAdapter ad = new PrintDocumentAdapter() {
            @Override public void onStart() { in.onStart(); }
            @Override public void onLayout(PrintAttributes o, PrintAttributes n, CancellationSignal c, LayoutResultCallback cb, Bundle x) { in.onLayout(o, plain(n), c, cb, x); }
            @Override public void onWrite(PageRange[] p, ParcelFileDescriptor d, CancellationSignal c, WriteResultCallback cb) { in.onWrite(p, d, c, cb); }
            @Override public void onFinish() { in.onFinish(); end.run(); if (w == keep) w.postDelayed(() -> { if (w == keep) drop(); }, 1500); }
        };
        PrintAttributes at = attrs(page);
        if (Hooks.print(a, ad, at, job)) return;
        ((PrintManager) a.getSystemService(Context.PRINT_SERVICE)).print(job, ad, at);
    }

    /* the margins are part of our pages (CSS). The web view adds a printer's own margins wrongly (about 8 times too big), so they are taken out */
    private static PrintAttributes plain(PrintAttributes n) {
        PrintAttributes.Builder b = new PrintAttributes.Builder().setMinMargins(PrintAttributes.Margins.NO_MARGINS);
        if (n.getMediaSize() != null) b.setMediaSize(n.getMediaSize());
        if (n.getResolution() != null) b.setResolution(n.getResolution());
        if (n.getColorMode() != 0) b.setColorMode(n.getColorMode());
        if (n.getDuplexMode() != 0) b.setDuplexMode(n.getDuplexMode());
        return b.build();
    }

    private static PrintAttributes attrs(JSONObject p) {
        String s = p == null ? "A4" : p.optString("size", "A4");
        PrintAttributes.MediaSize m = s.equals("LETTER") ? PrintAttributes.MediaSize.NA_LETTER : s.equals("LEGAL") ? PrintAttributes.MediaSize.NA_LEGAL : s.equals("A5") ? PrintAttributes.MediaSize.ISO_A5 : PrintAttributes.MediaSize.ISO_A4;
        if (p != null && p.optBoolean("land")) m = m.asLandscape();
        return new PrintAttributes.Builder().setMediaSize(m).setColorMode(PrintAttributes.COLOR_MODE_COLOR).setResolution(new PrintAttributes.Resolution("pdf", "pdf", 600, 600)).setMinMargins(PrintAttributes.Margins.NO_MARGINS).build();
    }
}
