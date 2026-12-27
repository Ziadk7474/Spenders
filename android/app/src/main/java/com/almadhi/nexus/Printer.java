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

    static void html(Activity a, String html, String title, JSONObject page, Bridge.Reply r) {
        WebView w = new WebView(a); keep = w;
        w.getSettings().setJavaScriptEnabled(false); w.getSettings().setTextZoom(100);
        w.setWebViewClient(new WebViewClient() {
            boolean done;
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest q) { return MainActivity.store.serve(q.getUrl()); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest q) { return true; }
            @Override public void onPageFinished(WebView v, String u) {
                if (done) return; done = true;
                /* a moment for the fonts and the pictures */
                v.postVisualStateCallback(1, new WebView.VisualStateCallback() { @Override public void onComplete(long id) { v.postDelayed(() -> { page(a, v, title, page, () -> { }); r.ok(true); }, 250); } });
            }
        });
        w.loadDataWithBaseURL(WebStore.START, html, "text/html", "utf-8", null);
    }

    static void page(Activity a, WebView w, String title, JSONObject page, Runnable end) {
        String job = title == null || title.trim().isEmpty() ? "am. nexus" : title.trim();
        PrintDocumentAdapter in = w.createPrintDocumentAdapter(job);
        PrintDocumentAdapter ad = new PrintDocumentAdapter() {
            @Override public void onStart() { in.onStart(); }
            @Override public void onLayout(PrintAttributes o, PrintAttributes n, CancellationSignal c, LayoutResultCallback cb, Bundle x) { in.onLayout(o, n, c, cb, x); }
            @Override public void onWrite(PageRange[] p, ParcelFileDescriptor d, CancellationSignal c, WriteResultCallback cb) { in.onWrite(p, d, c, cb); }
            @Override public void onFinish() { in.onFinish(); end.run(); if (w == keep) { keep = null; w.postDelayed(w::destroy, 1000); } }
        };
        PrintAttributes at = attrs(page);
        if (Hooks.print(a, ad, at, job)) return;
        ((PrintManager) a.getSystemService(Context.PRINT_SERVICE)).print(job, ad, at);
    }

    private static PrintAttributes attrs(JSONObject p) {
        String s = p == null ? "A4" : p.optString("size", "A4");
        PrintAttributes.MediaSize m = s.equals("LETTER") ? PrintAttributes.MediaSize.NA_LETTER : s.equals("LEGAL") ? PrintAttributes.MediaSize.NA_LEGAL : s.equals("A5") ? PrintAttributes.MediaSize.ISO_A5 : PrintAttributes.MediaSize.ISO_A4;
        if (p != null && p.optBoolean("land")) m = m.asLandscape();
        return new PrintAttributes.Builder().setMediaSize(m).setColorMode(PrintAttributes.COLOR_MODE_COLOR).setResolution(new PrintAttributes.Resolution("pdf", "pdf", 600, 600)).setMinMargins(PrintAttributes.Margins.NO_MARGINS).build();
    }
}
