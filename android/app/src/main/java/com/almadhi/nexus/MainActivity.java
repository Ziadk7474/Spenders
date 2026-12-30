package com.almadhi.nexus;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.webkit.WebViewCompat;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.Set;

/** The whole app: one full-screen web view that runs am. nexus from the files inside the APK. */
public class MainActivity extends Activity {
    static final String TAG = "nexus";
    static volatile boolean onScreen;
    private static final int REQ_NOTIFY = 11, REQ_FILE = 12;
    static WebStore store;

    WebView web;
    private FrameLayout box;
    private Bridge bridge;
    Haptics haptics;
    Glass glass;
    private boolean drawn;
    private int webVer;
    private ValueCallback<Uri[]> fileCb;
    Bridge.Reply notifyReply, signReply;
    private CancellationSignal bioCancel;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /* ── start ── */
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Hooks.start(this, getIntent());
        if (store == null) store = new WebStore(getApplicationContext());
        haptics = new Haptics(this);
        getWindow().setDecorFitsSystemWindows(false);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        smooth(lp);
        getWindow().setAttributes(lp);
        clearBars();

        PackageInfo wv = WebViewCompat.getCurrentWebViewPackage(this);
        try { webVer = Integer.parseInt(wv.versionName.split("\\.")[0]); } catch (Exception e) { webVer = 0; }
        box = new FrameLayout(this);
        box.setBackgroundColor(Color.WHITE);
        setContentView(box);
        /* the keyboard: newer web views (139+) shrink only the visible part by themselves, exactly like Chrome.
           Older ones need the room made here. */
        box.setOnApplyWindowInsetsListener((v, in) -> {
            Insets ime = in.getInsets(WindowInsets.Type.ime());
            /* the same with the phone's bars when full screen is off: a newer web view tells the page how much room they take */
            Insets bars = full() || webVer >= 139 ? Insets.NONE : in.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(0, bars.top, 0, Math.max(webVer < 139 ? ime.bottom : 0, bars.bottom));
            tellScreen();
            return in;
        });
        makeWeb();
        web.loadUrl(startUrl(getIntent()));

        /* keep the white start screen until the app has drawn, so nothing flashes */
        box.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            final long t0 = System.currentTimeMillis();
            @Override public boolean onPreDraw() { if (!drawn && System.currentTimeMillis() - t0 < 4000) return false; box.getViewTreeObserver().removeOnPreDrawListener(this); return true; }
        });
        Reminders.channel(this);
        if (webVer > 0 && webVer < 140 && !BuildConfig.DEBUG) ui.postDelayed(this::oldEngine, 6000);
        ui.postDelayed(() -> new Thread(() -> store.update()).start(), 20000);
    }

    /** the part of Android that draws the app is updated by the Play Store; very old ones are slow and can hang */
    private void oldEngine() {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setMessage("Update \"Android System WebView\" in the Play Store. This phone has an old version (" + webVer + "), and am. nexus can be slow or stop with it.")
                .setPositiveButton("Update", (d, w) -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.webview"))); } catch (ActivityNotFoundException ignored) { } })
                .setNegativeButton("Later", null).show();
    }

    /** the fastest refresh rate the screen has (120 Hz on the Fold) */
    private void smooth(WindowManager.LayoutParams lp) {
        try {
            if (Build.VERSION.SDK_INT >= 35) { getWindow().setFrameRateBoostOnTouchEnabled(true); getWindow().setFrameRatePowerSavingsBalanced(false); }
            Display d = getDisplay(); if (d == null) return;
            Display.Mode cur = d.getMode(), best = cur;
            for (Display.Mode m : d.getSupportedModes()) if (m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight() && m.getRefreshRate() > best.getRefreshRate()) best = m;
            lp.preferredDisplayModeId = best.getModeId();
        } catch (Exception ignored) { }
    }

    /* ── full screen on or off (Settings in the app). Off: the phone's status bar and its home / back buttons stay
          visible, the app's own colours run on under them ── */
    private SharedPreferences look() { return getSharedPreferences("look", MODE_PRIVATE); }
    boolean full() { return look().getBoolean("full", true); }
    void look(JSONObject o) {
        SharedPreferences.Editor e = look().edit();
        for (String k : new String[]{"full", "inkTop", "inkBottom"}) if (o.has(k)) e.putBoolean(k, o.optBoolean(k));
        e.apply(); bars();
    }
    private void bars() {
        WindowInsetsController c = getWindow().getInsetsController(); if (c == null) return;
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        int top = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, low = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        c.setSystemBarsAppearance((look().getBoolean("inkTop", false) ? top : 0) | (look().getBoolean("inkBottom", true) ? low : 0), top | low);
        if (full()) c.hide(WindowInsets.Type.systemBars()); else c.show(WindowInsets.Type.systemBars());
    }
    @SuppressWarnings("deprecation") private void clearBars() {
        getWindow().setNavigationBarContrastEnforced(false); getWindow().setStatusBarContrastEnforced(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT); getWindow().setNavigationBarColor(Color.TRANSPARENT);
    }
    /** what the page has to know about the screen: the exact middle and size of the camera hole, and the room the phone's bars take (in page units) */
    JSONObject screen() {
        JSONObject o = new JSONObject();
        try {
            float d = getResources().getDisplayMetrics().density;
            WindowInsets in = getWindowManager().getCurrentWindowMetrics().getWindowInsets();
            o.put("full", full());
            Insets b = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            o.put("top", b.top / d).put("bottom", b.bottom / d);
            DisplayCutout c = in.getDisplayCutout(); if (c == null) return o;
            RectF r = new RectF();
            if (Build.VERSION.SDK_INT >= 31 && c.getCutoutPath() != null) c.getCutoutPath().computeBounds(r, true);
            if (r.isEmpty()) r.set(c.getBoundingRectTop());
            if (r.isEmpty() || r.width() > 260 * d) return o;
            float w = r.width(), h = r.height();
            if (h > w * 1.15f && r.top < 2) { r.top = r.bottom - w; h = w; }     /* some phones give the strip from the edge down to the hole */
            o.put("cx", r.centerX() / d).put("cy", r.centerY() / d).put("cd", Math.min(w, h) / d);
        } catch (Exception e) { Log.w(TAG, "screen", e); }
        return o;
    }
    private String lastScreen = "";
    private void tellScreen() { ui.removeCallbacks(screenJob); ui.postDelayed(screenJob, 60); }
    private final Runnable screenJob = () -> { if (bridge == null) return; JSONObject o = screen(); String s = o.toString(); if (s.equals(lastScreen)) return; lastScreen = s; bridge.event("screen", o); };
    /** places where a sideways slide belongs to the app (the bottom bar), not to Android's "back" swipe */
    void edges(org.json.JSONArray a) {
        float d = getResources().getDisplayMetrics().density; java.util.ArrayList<Rect> l = new java.util.ArrayList<>();
        for (int i = 0; a != null && i < a.length() && i < 6; i++) { org.json.JSONArray q = a.optJSONArray(i); if (q != null && q.length() == 4) l.add(new Rect((int) (q.optDouble(0) * d), (int) (q.optDouble(1) * d), (int) (q.optDouble(2) * d), (int) (q.optDouble(3) * d))); }
        if (web != null) web.setSystemGestureExclusionRects(l);
    }

    private void makeWeb() {
        web = new WebView(this);
        glass = new Glass(web);
        web.setBackgroundColor(Color.WHITE);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setHapticFeedbackEnabled(false);   /* the app gives its own ticks; Android's long-press buzz on top of them felt like extra taps */
        if (Build.VERSION.SDK_INT >= 35) web.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH);   /* Android 15+: ask for the full 120 also while nothing is touched */
        web.setVerticalScrollBarEnabled(false); web.setHorizontalScrollBarEnabled(false);
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false); s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true); s.setLoadWithOverviewMode(false); s.setSupportZoom(false);
        s.setTextZoom(100);   /* the same letter size as in Chrome, whatever the phone's font size is */
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")").replace("Version/4.0 ", "") + " AMNexus/" + BuildConfig.VERSION_NAME);
        web.setWebViewClient(new Client()); web.setWebChromeClient(new Chrome());
        web.setDownloadListener((url, ua, cd, type, len) -> { if (url.startsWith("http")) external(Uri.parse(url)); });
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);

        Set<String> ours = Collections.singleton(WebStore.ORIGIN);
        bridge = new Bridge(this);
        WebViewCompat.addWebMessageListener(web, "AMBridge", ours, bridge);
        try {
            JSONObject init = new JSONObject().put("perm", notifyState()).put("bio", canBio()).put("version", BuildConfig.VERSION_NAME).put("tick", haptics.has()).put("glass", Glass.can()).put("glass2", Glass.can()).put("screen", screen()).put("token", freshToken() != null);
            String js = WebStore.str(getAssets().open("am-native.js")).replace("__AMN_INIT__", init.toString());
            WebViewCompat.addDocumentStartJavaScript(web, js, ours);
        } catch (Exception e) { throw new RuntimeException(e); }
        box.addView(web, 0, new FrameLayout.LayoutParams(-1, -1));
        web.requestFocus();
    }

    void behind(WebView w) { float d = getResources().getDisplayMetrics().density; w.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS); w.setFocusable(false); box.addView(w, 0, new FrameLayout.LayoutParams((int) (816 * d), (int) (1056 * d))); }

    /* opened from a notification or shortcut: kept until the page asks for it, so it is never lost while the app is still starting */
    private JSONObject pendingOpen;
    JSONObject takeOpen() { JSONObject o = pendingOpen; pendingOpen = null; return o; }
    private boolean wantsOpen(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u == null || !"amnexus".equals(u.getScheme()) || !"open".equals(u.getAuthority())) return false;
        String tag = u.getQueryParameter("tag"); if (tag != null) getSystemService(NotificationManager.class).cancel(tag, 1);
        try { pendingOpen = new JSONObject().put("hash", hash(u)).put("chq", u.getQueryParameter("chq")).put("clear", u.getQueryParameter("clear") != null); } catch (Exception ignored) { }
        i.setData(null);
        return true;
    }
    private String startUrl(Intent i) {
        /* the page address says it too, so the app does not go back to the last page first */
        Uri u = i == null ? null : i.getData(); String h = u == null ? "" : hash(u);
        return WebStore.START + (wantsOpen(i) ? h : "");
    }
    private static String hash(Uri u) { String h = String.valueOf(u.getQueryParameter("hash")); return h.matches("#(cheques|new-bill|new-sale|statement)") ? h : ""; }

    /* ── coming back: notification, shortcut, or the Google sign-in from Chrome ── */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i); setIntent(i);
        Uri u = i.getData(); if (u == null || !"amnexus".equals(u.getScheme())) return;
        if ("auth".equals(u.getAuthority())) { signedIn(u); return; }
        if (wantsOpen(i)) bridge.event("open", null);
    }

    /* ── Google sign-in in Chrome ── */
    private SharedPreferences sign() { return getSharedPreferences("sign", MODE_PRIVATE); }
    private String freshToken() { SharedPreferences p = sign(); return System.currentTimeMillis() - p.getLong("tokenAt", 0) < 10 * 60000L ? p.getString("token", null) : null; }
    void signIn(Bridge.Reply r) {
        String t = freshToken();
        if (t != null) { sign().edit().clear().apply(); r.ok(t); return; }
        byte[] n = new byte[24]; new SecureRandom().nextBytes(n);
        String state = android.util.Base64.encodeToString(n, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        sign().edit().putString("state", state).putLong("stateAt", System.currentTimeMillis()).remove("token").apply();
        signReply = r;
        Hooks.log("signin-state " + state);
        Uri u = Uri.parse(WebStore.ORIGIN + WebStore.BASE + "signin.html?state=" + state);
        Intent i = new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE);
        try { startActivity(new Intent(i).setPackage("com.android.chrome")); }
        catch (ActivityNotFoundException e) { try { startActivity(i); } catch (ActivityNotFoundException e2) { signReply = null; r.fail("auth/no-browser", "No browser on this phone"); } }
    }
    private void signedIn(Uri u) {
        SharedPreferences p = sign();
        String st = p.getString("state", null), tok = u.getQueryParameter("idToken");
        /* only the answer to our own request, within 15 minutes */
        if (st == null || tok == null || !st.equals(u.getQueryParameter("state")) || System.currentTimeMillis() - p.getLong("stateAt", 0) > 15 * 60000L) { Log.w(TAG, "sign-in answer not ours, ignored"); return; }
        Intent clean = getIntent(); if (clean != null) clean.setData(null);
        if (signReply != null) { p.edit().clear().apply(); Bridge.Reply r = signReply; signReply = null; r.ok(tok); }
        else { p.edit().clear().putString("token", tok).putLong("tokenAt", System.currentTimeMillis()).commit(); recreate(); }   /* the phone had closed the app meanwhile */
    }

    /* ── life ── */
    @Override protected void onStart() { super.onStart(); onScreen = true; }
    @Override protected void onStop() { onScreen = false; super.onStop(); }
    @Override protected void onResume() {
        super.onResume(); bars(); web.onResume();
        try { bridge.event("perm", new JSONObject().put("perm", notifyState())); } catch (Exception ignored) { }
        Uri u = getIntent() == null ? null : getIntent().getData();
        if (u != null && "auth".equals(u.getAuthority())) signedIn(u);
        /* came back from Chrome without signing in: the button works again */
        final Bridge.Reply r = signReply;
        if (r != null) ui.postDelayed(() -> { if (signReply == r && onScreen) { signReply = null; r.fail("auth/popup-closed-by-user", "closed"); } }, 1200);
    }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) { bars(); ui.postDelayed(() -> { if (web != null && hasWindowFocus() && !web.hasFocus()) web.requestFocus(); }, 250); } }   /* after the print screen Android left nothing focused: the page did not know you were back */
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); bars(); tellScreen(); WindowManager.LayoutParams lp = getWindow().getAttributes(); smooth(lp); getWindow().setAttributes(lp); }   /* fold / unfold / turn: the page stays as it is */
    @Override protected void onDestroy() { if (web != null) { box.removeView(web); web.destroy(); web = null; } super.onDestroy(); }
    @SuppressWarnings("deprecation") @Override public void onBackPressed() { if (web != null && web.canGoBack()) web.goBack(); else finish(); }

    void external(Uri u) {
        String s = String.valueOf(u.getScheme());
        if (!s.matches("https?|tel|mailto|sms|geo|whatsapp")) return;
        try { startActivity(new Intent(s.equals("tel") ? Intent.ACTION_DIAL : s.equals("mailto") ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException e) { Log.w(TAG, "no app for " + s); }
    }

    /* ── notifications allowed? ── */
    String notifyState() {
        boolean on = getSystemService(NotificationManager.class).areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return getPreferences(MODE_PRIVATE).getBoolean("askedNotify", false) && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ? "denied" : "default";
        return on ? "granted" : "denied";
    }
    void askNotify(Bridge.Reply r) {
        String s = notifyState();
        if (s.equals("default")) { notifyReply = r; getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotify", true).apply(); requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY); return; }
        if (s.equals("denied")) try { startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName())); } catch (Exception ignored) { }
        r.ok(s);
    }
    @Override public void onRequestPermissionsResult(int q, String[] p, int[] g) { if (q == REQ_NOTIFY && notifyReply != null) { Bridge.Reply r = notifyReply; notifyReply = null; r.ok(notifyState()); } }

    /* ── fingerprint / face ── */
    private static final int BIO = BiometricManager.Authenticators.BIOMETRIC_WEAK;
    boolean canBio() { return getSystemService(BiometricManager.class).canAuthenticate(BIO) == BiometricManager.BIOMETRIC_SUCCESS; }
    void bio(Bridge.Reply r) {
        bioStop();
        final CancellationSignal cs = bioCancel = new CancellationSignal();
        new BiometricPrompt.Builder(this).setTitle("am. nexus").setSubtitle("Unlock the app").setAllowedAuthenticators(BIO).setConfirmationRequired(false)
                .setNegativeButton("Use PIN", getMainExecutor(), (d, w) -> r.fail("cancel", "cancelled")).build()
                .authenticate(cs, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult x) { r.ok(true); }
                    @Override public void onAuthenticationError(int code, CharSequence m) { r.fail("bio", String.valueOf(m)); }
                });
    }
    void printed() { bridge.event("printed", null); }
    void bioStop() { if (bioCancel != null) { bioCancel.cancel(); bioCancel = null; } }

    /* ── page ── */
    private final class Client extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            if (!"GET".equals(r.getMethod())) return null;
            WebResourceResponse t = Hooks.intercept(MainActivity.this, r.getUrl()); if (t != null) return t;
            return store.serve(r.getUrl());
        }
        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl(); String p = String.valueOf(u.getPath());
            if (!r.isForMainFrame() && !"tel".equals(u.getScheme())) return false;
            if (WebStore.HOST.equals(u.getHost()) && (p.equals(WebStore.BASE) || p.equals(WebStore.BASE + "index.html"))) return false;
            external(u); return true;
        }
        @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap f) { store.starting(); glass.off(); }   /* a restart (update) must not keep the old page's glass on the screen */
        @Override public void onPageCommitVisible(WebView v, String url) { drawn = true; box.invalidate(); }
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            /* the phone took the page's memory (long time in the background): open it again instead of closing the app */
            Log.w(TAG, "page process gone, crash=" + d.didCrash());
            box.removeView(v); v.destroy(); makeWeb(); web.loadUrl(WebStore.START); return true;
        }
    }

    private final class Chrome extends WebChromeClient {
        @Override public boolean onConsoleMessage(ConsoleMessage m) { if (BuildConfig.DEBUG) Log.i("nexus-js", m.messageLevel() + " " + m.message() + " @" + m.lineNumber()); return true; }
        @Override public void onPermissionRequest(PermissionRequest r) { r.deny(); }
        private AlertDialog.Builder dlg(String m) { return new AlertDialog.Builder(MainActivity.this).setMessage(m); }
        @Override public boolean onJsAlert(WebView v, String u, String m, JsResult r) { dlg(m).setPositiveButton("OK", (d, w) -> r.confirm()).setOnCancelListener(d -> r.cancel()).show(); return true; }
        @Override public boolean onJsConfirm(WebView v, String u, String m, JsResult r) { dlg(m).setPositiveButton("OK", (d, w) -> r.confirm()).setNegativeButton("Cancel", (d, w) -> r.cancel()).setOnCancelListener(d -> r.cancel()).show(); return true; }
        @Override public boolean onJsPrompt(WebView v, String u, String m, String def, JsPromptResult r) {
            EditText t = new EditText(MainActivity.this); t.setText(def);
            dlg(m).setView(t).setPositiveButton("OK", (d, w) -> r.confirm(t.getText().toString())).setNegativeButton("Cancel", (d, w) -> r.cancel()).setOnCancelListener(d -> r.cancel()).show(); return true;
        }
        @Override public boolean onJsBeforeUnload(WebView v, String u, String m, JsResult r) { r.confirm(); return true; }
        @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
            if (fileCb != null) fileCb.onReceiveValue(null);
            fileCb = cb;
            Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
            String[] types = Bridge.mimes(p.getAcceptTypes());
            if (types.length == 1) i.setType(types[0]); else if (types.length > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types);
            try { startActivityForResult(i, REQ_FILE); } catch (ActivityNotFoundException e) { fileCb = null; cb.onReceiveValue(null); }
            return true;
        }
    }
    @Override protected void onActivityResult(int q, int res, Intent d) {
        if (q != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && d != null) {
            if (d.getClipData() != null) { out = new Uri[d.getClipData().getItemCount()]; for (int i = 0; i < out.length; i++) out[i] = d.getClipData().getItemAt(i).getUri(); }
            else if (d.getData() != null) out = new Uri[]{ d.getData() };
        }
        fileCb.onReceiveValue(out); fileCb = null;
    }
}
