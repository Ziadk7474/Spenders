package com.almadhi.nexus;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Updates the Android app from inside the app: downloads the new APK, checks it, hands it to Android's own installer.
 * Only from our own page, only a file with the expected fingerprint (sha-256), only signed with the same key as this app
 * (Android checks the key once more). The books and the sign-in stay: an update never clears the app's data.
 */
public final class Updater extends BroadcastReceiver {
    private static final String FROM = WebStore.ORIGIN + WebStore.BASE + "app/";
    private static MainActivity screen;
    private static Bridge.Reply reply;

    /** runs on the background thread of the bridge */
    static void run(MainActivity a, JSONObject o, Bridge.Reply r, java.util.function.IntConsumer pct) throws Exception {
        String url = o.getString("url"), sha = o.getString("sha256").toLowerCase();
        if (!url.startsWith(FROM) || url.contains("..")) { r.fail("url", "This update is not from our page"); return; }
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            a.runOnUiThread(() -> { try { a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()))); } catch (Exception ignored) { } });
            r.fail("allow", "Allow am. nexus there, come back and tap Update again"); return;
        }
        File f = new File(a.getCacheDir(), "update.apk"); f.delete();
        HttpURLConnection c = (HttpURLConnection) new URL(Hooks.site(url)).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(30000); c.setUseCaches(false);
        if (c.getResponseCode() != 200) { c.disconnect(); r.fail("net", "Could not download. Try again"); return; }
        long all = c.getContentLengthLong(), got = 0; int last = -1; MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(f)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) { out.write(b, 0, n); md.update(b, 0, n); got += n; int p = all > 0 ? (int) (got * 99 / all) : 0; if (p != last && p % 3 == 0) { last = p; pct.accept(p); } }
        } catch (IOException e) { f.delete(); r.fail("net", "The download stopped. Try again"); return; }
        StringBuilder h = new StringBuilder(); for (byte x : md.digest()) h.append(String.format("%02x", x));
        if (!h.toString().equals(sha) || !sameKey(a, f)) { f.delete(); r.fail("check", "The file is not right, so it was not installed"); return; }
        pct.accept(100);
        install(a, f, r);
    }

    private static boolean sameKey(Context c, File f) {
        try {
            PackageManager pm = c.getPackageManager(); int fl = PackageManager.GET_SIGNING_CERTIFICATES;
            PackageInfo n = pm.getPackageArchiveInfo(f.getPath(), fl), me = pm.getPackageInfo(c.getPackageName(), fl);
            if (n == null || !c.getPackageName().equals(n.packageName) || n.getLongVersionCode() < me.getLongVersionCode()) return false;
            Signature[] x = n.signingInfo.getApkContentsSigners(), y = me.signingInfo.getApkContentsSigners();
            return Arrays.equals(x, y);
        } catch (Exception e) { Log.w("nexus", "apk check", e); return false; }
    }

    private static void install(MainActivity a, File f, Bridge.Reply r) throws Exception {
        PackageInstaller pi = a.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(a.getPackageName()); p.setSize(f.length());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);   /* after the first time Android may do it without asking */
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("app", 0, f.length())) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n); s.fsync(out); }
            screen = a; reply = r;
            Intent i = new Intent(a, Updater.class);
            s.commit(PendingIntent.getBroadcast(a, id, i, PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        }
        f.delete();
    }

    @SuppressWarnings("deprecation") @Override public void onReceive(Context c, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        Hooks.log("update status " + st);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) (screen != null ? screen : c).startActivity(screen != null ? ask : ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Bridge.Reply r = reply; reply = null; screen = null;
        if (r == null) return;
        if (st == PackageInstaller.STATUS_SUCCESS) r.ok(true);
        else if (st == PackageInstaller.STATUS_FAILURE_ABORTED) r.fail("abort", "Not updated. You can do it any time");
        else r.fail("install", "Android could not install it (" + st + ")");
    }
}
