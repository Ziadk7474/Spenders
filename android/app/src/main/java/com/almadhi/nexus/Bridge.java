package com.almadhi.nexus;

import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.webkit.WebView;

import androidx.core.content.FileProvider;
import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** What the app may ask the phone for. Only our own page can call this (the web view checks the address). */
final class Bridge implements WebViewCompat.WebMessageListener {
    interface Reply { void ok(Object r); void fail(String code, String msg); }
    private final MainActivity a;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private volatile JavaScriptReplyProxy page;

    Bridge(MainActivity a) { this.a = a; }

    @Override public void onPostMessage(WebView v, WebMessageCompat msg, Uri origin, boolean main, JavaScriptReplyProxy p) {
        if (!main) return;
        page = p;
        String raw = String.valueOf(msg.getData());
        if (raw.startsWith("G")) { if (raw.length() > 1) a.glass.frame(raw, false); else a.glass.end(); return; }   /* a frame of the glass: many per second, no answer */
        if (raw.startsWith("M")) { if (raw.length() > 1) a.glass.frame(raw, true); else a.glass.endMenu(); return; }   /* the same for the 3-dot menu */
        /* (1.4) a big message is a picture for the glass: read on the other thread, so nothing on the screen has to wait */
        if (raw.length() > 6000 && raw.lastIndexOf("\"m\":\"glass", 60) >= 0) { Glass.WORK.execute(() -> { try { take(new JSONObject(raw), p); } catch (Exception e) { Log.w("nexus", "message", e); } }); return; }
        try { take(new JSONObject(raw), p); } catch (Exception e) { Log.w("nexus", "message", e); }
    }
    private void take(JSONObject d, JavaScriptReplyProxy p) {
        try {
            final int id = d.getInt("id"); final boolean[] done = {false};
            Reply r = new Reply() {
                public void ok(Object x) { send(true, x, null, null); }
                public void fail(String c, String m) { send(false, null, c, m); }
                private void send(boolean ok, Object x, String c, String m) {
                    a.runOnUiThread(() -> { if (done[0]) return; done[0] = true; try { p.postMessage(new JSONObject().put("id", id).put("ok", ok).put("r", x == null ? JSONObject.NULL : x).put("code", c).put("msg", m).toString()); } catch (Exception e) { Log.w("nexus", "reply", e); } });
                }
            };
            try { run(d.getString("m"), d.optJSONObject("a"), r); } catch (Exception e) { Log.w("nexus", "call " + d.optString("m"), e); r.fail("error", String.valueOf(e.getMessage())); }
        } catch (Exception e) { Log.w("nexus", "message", e); }
    }

    void event(String ev, JSONObject d) { JavaScriptReplyProxy p = page; if (p != null) try { p.postMessage(new JSONObject().put("ev", ev).put("d", d).toString()); } catch (Exception ignored) { } }

    private interface Job { Object run() throws Exception; }
    private void later(Reply r, Job j) { bg.execute(() -> { try { r.ok(j.run()); } catch (Exception e) { Log.w("nexus", "job", e); r.fail("error", String.valueOf(e.getMessage())); } }); }

    private void run(String m, JSONObject o, Reply r) throws Exception {
        switch (m) {
            case "ready": MainActivity.store.ready(); r.ok(true); break;
            case "takeOpen": r.ok(a.takeOpen()); break;
            case "askNotify": a.askNotify(r); break;
            case "notify": Reminders.notify(a, o.optString("title"), o.optString("body"), o.optString("tag", "am"), o.optString("chq")); r.ok(true); break;
            case "cancelNotify": a.getSystemService(NotificationManager.class).cancel(o.optString("tag"), 1); r.ok(true); break;
            case "haptic": a.haptics.play(o.optString("k", "tap"), o.optInt("l", 1)); r.ok(true); break;
            case "installApk": bg.execute(() -> { try { Updater.run(a, o, r, p -> a.runOnUiThread(() -> { try { event("apk", new JSONObject().put("pct", p)); } catch (Exception ignored) { } })); } catch (Exception e) { Log.w("nexus", "update", e); r.fail("error", "Could not update. Try again"); } }); break;
            case "glass": Glass.WORK.execute(() -> a.glass.set(o, false, r)); break;
            case "glassMenu": Glass.WORK.execute(() -> a.glass.set(o, true, r)); break;
            case "glassSnap": { org.json.JSONArray q = o.optJSONArray("b"); a.glass.snap(a.getWindow(), (float) o.optDouble("r", 40), q == null || q.length() != 4 ? new android.graphics.Rect() : new android.graphics.Rect(q.getInt(0), q.getInt(1), q.getInt(2), q.getInt(3)), r); break; }
            case "look": a.look(o); r.ok(a.screen()); break;
            case "edges": a.edges(o.optJSONArray("r")); r.ok(true); break;
            case "bio": a.bio(r); break;
            case "bioCancel": a.bioStop(); r.ok(true); break;
            case "copy": a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("am. nexus", o.optString("text"))); r.ok(true); break;
            case "openUrl": a.external(Uri.parse(o.optString("url"))); r.ok(true); break;
            case "signIn": a.signIn(r); break;
            case "signedOut": later(r, () -> { Reminders.forget(a.getApplicationContext()); return true; }); break;
            case "reminders": later(r, () -> { Reminders.save(a.getApplicationContext(), o); return true; }); break;
            case "testReminder": Reminders.test(a); r.ok(true); break;
            case "printHtml": Printer.html(a, o.getString("html"), o.optString("title"), o.optJSONObject("page"), r); break;
            case "printPage": Printer.page(a, a.web, o.optString("title"), o.optJSONObject("page"), () -> event("afterprint", null)); r.ok(true); break;
            case "save": later(r, () -> save(o.optString("name", "file"), o.optString("type"), Base64.decode(o.getString("data"), 0))); break;
            case "openFile": a.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(o.getString("uri")), o.optString("type")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); r.ok(true); break;
            case "shareFile": { ArrayList<Uri> l = new ArrayList<>(); l.add(Uri.parse(o.getString("uri"))); send(l, o.optString("type"), "", ""); r.ok(true); break; }
            case "share": later(r, () -> { share(o); return true; }); break;
            default: r.fail("unknown", m);
        }
    }

    /* ── files ── */
    JSONObject save(String name, String type, byte[] data) throws Exception {
        name = clean(name); if (type.isEmpty() || type.equals("application/octet-stream")) type = mime(name);
        ContentResolver cr = a.getContentResolver(); ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name); v.put(MediaStore.Downloads.MIME_TYPE, type); v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS); v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v); if (u == null) throw new java.io.IOException("no space");
        try (OutputStream s = cr.openOutputStream(u)) { s.write(data); } catch (Exception e) { cr.delete(u, null, null); throw e; }
        ContentValues d = new ContentValues(); d.put(MediaStore.Downloads.IS_PENDING, 0); cr.update(u, d, null, null);
        try (Cursor c = cr.query(u, new String[]{MediaStore.Downloads.DISPLAY_NAME}, null, null, null)) { if (c != null && c.moveToFirst()) name = c.getString(0); }
        return new JSONObject().put("uri", u.toString()).put("name", name).put("type", type);
    }
    private void share(JSONObject o) throws Exception {
        JSONArray fs = o.optJSONArray("files"); ArrayList<Uri> l = new ArrayList<>(); String type = null;
        File dir = new File(a.getCacheDir(), "share"); File[] old = dir.listFiles(); if (old != null) for (File f : old) if (System.currentTimeMillis() - f.lastModified() > 3600000L) f.delete(); dir.mkdirs();
        for (int i = 0; fs != null && i < fs.length(); i++) {
            JSONObject f = fs.getJSONObject(i); File x = new File(dir, clean(f.optString("name", "file")));
            try (FileOutputStream s = new FileOutputStream(x)) { s.write(Base64.decode(f.getString("data"), 0)); }
            l.add(FileProvider.getUriForFile(a, BuildConfig.APPLICATION_ID + ".files", x)); String t = f.optString("type"); type = type == null || type.equals(t) ? t : "*/*";
        }
        send(l, type, o.optString("title"), o.optString("text"));
    }
    private void send(ArrayList<Uri> l, String type, String title, String text) {
        Intent i = new Intent(l.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND).setType(l.isEmpty() ? "text/plain" : type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (l.size() > 1) i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, l); else if (l.size() == 1) i.putExtra(Intent.EXTRA_STREAM, l.get(0));
        if (!l.isEmpty()) { ClipData c = ClipData.newRawUri("", l.get(0)); for (int k = 1; k < l.size(); k++) c.addItem(new ClipData.Item(l.get(k))); i.setClipData(c); }
        if (!text.isEmpty()) i.putExtra(Intent.EXTRA_TEXT, text);
        if (!title.isEmpty()) i.putExtra(Intent.EXTRA_SUBJECT, title);
        a.runOnUiThread(() -> a.startActivity(Intent.createChooser(i, title.isEmpty() ? null : title)));
    }
    private static String clean(String n) { n = n.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "-").trim(); if (n.isEmpty() || n.startsWith(".")) n = "file" + n; return n.length() > 120 ? n.substring(n.length() - 120) : n; }
    private static String mime(String n) {
        String e = n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (e.equals("ics")) return "text/calendar"; if (e.equals("csv")) return "text/csv"; if (e.equals("json")) return "application/json";
        String t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e); return t == null ? "application/octet-stream" : t;
    }
    static String[] mimes(String[] acc) {
        Set<String> s = new LinkedHashSet<>();
        for (String x : acc) for (String t : x.split(",")) { t = t.trim(); if (t.isEmpty()) continue; if (t.startsWith(".")) { String e = t.substring(1).toLowerCase(Locale.ROOT); s.add(mime("x" + t)); if (e.equals("csv")) { s.add("text/comma-separated-values"); s.add("text/plain"); } if (e.equals("json")) s.add("text/plain"); } else s.add(t); }
        if (s.contains("application/octet-stream")) return new String[0];
        return s.toArray(new String[0]);
    }
}
