package com.almadhi.nexus;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceResponse;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The app's own files. Everything is inside the APK (assets/www, assets/ext), so it opens at once, also with no internet.
 * When a newer version is published on the website it is downloaded whole, checked, and only then used.
 * A version that does not start three times in a row is dropped and the last good one is used again.
 * Only program files are handled here — never the books (they live in Firebase and in the web view's own storage).
 */
final class WebStore {
    static final String HOST = "ziadk7474.github.io", BASE = "/Spenders/", ORIGIN = "https://" + HOST;
    static final String START = ORIGIN + BASE + "index.html";
    private static final String TAG = "nexus";
    private final AssetManager am;
    private final SharedPreferences sp;
    private final File root;
    private final int bundled;
    private final Object updLock = new Object();
    private volatile int active;

    WebStore(Context c) {
        am = c.getAssets();
        sp = c.getSharedPreferences("web", Context.MODE_PRIVATE);
        root = new File(c.getFilesDir(), "www");
        int b = 0;
        try (InputStream in = am.open("www/version.json")) { b = new JSONObject(str(in)).optInt("build"); } catch (Exception e) { Log.w(TAG, "version", e); }
        bundled = b;
        pick();
    }

    private void pick() {
        int cur = sp.getInt("cur", 0);
        active = cur > bundled && cur != sp.getInt("bad", -1) && new File(root, cur + "/index.html").isFile() ? cur : bundled;
        File[] fs = root.listFiles();
        if (fs != null) for (File f : fs) if (!f.getName().equals(String.valueOf(active))) wipe(f);
    }

    int build() { return active; }

    /** counts starts; a downloaded version that never reports "ready" is dropped after three tries */
    void starting() {
        if (active == bundled) return;
        int t = sp.getInt("tries", 0) + 1;
        if (t > 3) { Log.w(TAG, "build " + active + " does not start, going back"); sp.edit().putInt("bad", active).putInt("tries", 0).commit(); pick(); }
        else sp.edit().putInt("tries", t).commit();
    }

    void ready() { sp.edit().putInt("tries", 0).apply(); }

    WebResourceResponse serve(Uri u) {
        String host = u.getHost(), path = u.getPath();
        if (host == null || path == null) return null;
        try {
            if (host.equals(HOST)) {
                if (!path.startsWith(BASE)) return null;
                String rel = path.substring(BASE.length());
                if (rel.isEmpty()) rel = "index.html";
                if (rel.contains("..") || rel.startsWith("Cheque-viewer") || rel.equals("signin.html")) return null;
                if (rel.equals("version.json")) return resp("application/json", new ByteArrayInputStream(update().getBytes(StandardCharsets.UTF_8)));
                if (rel.equals("app.json")) try { return resp("application/json", get(ORIGIN + BASE + "app.json?t=" + System.currentTimeMillis())); } catch (IOException e) { return new WebResourceResponse("application/json", "utf-8", 404, "none", new HashMap<>(), new ByteArrayInputStream(new byte[0])); }
                InputStream in = file(rel);
                return in == null ? null : resp(mime(rel), in);
            }
            if (host.equals("www.gstatic.com") && path.startsWith("/firebasejs/")) return ext("firebase" + path.substring("/firebasejs".length()), "text/javascript");
            if (host.equals("fonts.gstatic.com")) return ext("fonts" + path, "font/woff2");
            if (host.equals("fonts.googleapis.com")) return ext("css/" + key(u.toString()) + ".css", "text/css");
        } catch (Exception e) { Log.w(TAG, "serve " + path, e); }
        return null;
    }

    private InputStream file(String rel) {
        try { if (active != bundled) { File f = new File(root, active + "/" + rel); if (f.isFile()) return new FileInputStream(f); } } catch (IOException ignored) { }
        try { return am.open("www/" + rel); } catch (IOException e) { return null; }
    }

    private WebResourceResponse ext(String rel, String type) {
        try { return resp(type, am.open("ext/" + rel)); } catch (IOException e) { return null; }   /* not stored: the web view gets it from the internet */
    }

    static WebResourceResponse resp(String type, InputStream in) {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        boolean text = type.startsWith("text/") || type.contains("json") || type.contains("javascript");
        return new WebResourceResponse(type, text ? "utf-8" : null, 200, "OK", h, in);
    }

    static String key(String url) {   /* same as android/bundle.py */
        long h = 5381;
        for (int i = 0; i < url.length(); i++) h = ((h << 5) + h + url.charAt(i)) & 0xffffffffL;
        return Long.toString(h, 36);
    }

    private static String mime(String f) {
        String e = f.substring(f.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        switch (e) {
            case "html": return "text/html";
            case "js": case "mjs": return "text/javascript";
            case "css": return "text/css";
            case "json": return "application/json";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "svg": return "image/svg+xml";
            case "woff2": return "font/woff2";
            default: return "application/octet-stream";
        }
    }

    /**
     * Looks for a newer version and, if there is one, downloads it completely. Returns the version note the app may see:
     * the new one only when it is really here and checked, otherwise the one that is running.
     */
    String update() {
        synchronized (updLock) {
            try {
                String v = str(get(ORIGIN + BASE + "version.json?t=" + System.currentTimeMillis()));
                int nb = new JSONObject(v).optInt("build");
                if (nb > active && nb != sp.getInt("bad", -1)) {
                    byte[] html = all(get(ORIGIN + BASE + "index.html?v=" + nb + "-" + System.currentTimeMillis() / 60000));
                    String s = new String(html, StandardCharsets.UTF_8);
                    /* whole file, right version — GitHub can answer with the old page for a minute after a publish */
                    if (html.length < 1000000 || !s.contains("AM_BUILD=" + nb + ";") || !s.trim().endsWith("</html>")) return note();
                    File tmp = new File(root, "tmp"), dir = new File(root, String.valueOf(nb));
                    wipe(tmp); wipe(dir); tmp.mkdirs();
                    put(new File(tmp, "index.html"), html);
                    put(new File(tmp, "version.json"), v.getBytes(StandardCharsets.UTF_8));
                    String[] small = am.list("www");
                    if (small != null) for (String f : small) if (f.endsWith(".png") || (f.endsWith(".json") && !f.equals("version.json"))) try { put(new File(tmp, f), all(get(ORIGIN + BASE + f + "?v=" + nb))); } catch (IOException ignored) { }
                    if (!tmp.renameTo(dir)) return note();
                    sp.edit().putInt("cur", nb).putInt("tries", 0).commit();
                    active = nb;
                    Log.i(TAG, "updated to build " + nb);
                }
            } catch (Exception e) { Log.i(TAG, "update check: " + e.getMessage()); }
            return note();
        }
    }

    private String note() {
        try (InputStream in = file("version.json")) { return str(in); } catch (Exception e) { return "{\"build\":" + active + "}"; }
    }

    private static InputStream get(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(Hooks.site(u)).openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(20000); c.setUseCaches(false);
        if (c.getResponseCode() != 200) { c.disconnect(); throw new IOException("HTTP " + c.getResponseCode()); }
        return c.getInputStream();
    }

    static byte[] all(InputStream in) throws IOException {
        try (InputStream i = in) { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[65536]; int n; while ((n = i.read(b)) > 0) o.write(b, 0, n); return o.toByteArray(); }
    }
    static String str(InputStream in) throws IOException { return new String(all(in), StandardCharsets.UTF_8); }
    private static void put(File f, byte[] b) throws IOException { try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); o.getFD().sync(); } }
    private static void wipe(File f) { File[] l = f.listFiles(); if (l != null) for (File x : l) wipe(x); f.delete(); }
}
