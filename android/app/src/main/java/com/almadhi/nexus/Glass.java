package com.almadhi.nexus;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.PixelCopy;
import android.view.Window;
import android.webkit.WebView;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The liquid glass. The page itself is the picture that gets bent: the phone's graphics chip draws the page once, and a
    small shader redraws only the parts that are glass, reading the real page under them (a web page cannot do that).
    The shader text, the words and the movement come from the page, so the look can be tuned without a new app.
    Android 13 and newer; older phones keep the web version.
      layer 1  the bottom bar, the switches, the notices
      (1.4) for the 3-dot menu the phone takes a small photo of the screen when the finger lands and softens it once; the
            menu's glass looks through that instead of blurring the page again for every point of every frame
      layer 2  only for tests: the menu with a shader of its own. Never both layers at once.
    (1.4) Pictures are unpacked and handed to the graphics chip on their own thread: on the drawing thread that was a
    freeze of a tenth of a second, right in the middle of an animation. */
final class Glass {
    static boolean can() { return Build.VERSION.SDK_INT >= 33; }
    static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final WebView w;
    private RuntimeShader sh, sh2;
    private float[] u, u2;
    private boolean on, on2, photo;

    Glass(WebView w) { this.w = w; }

    /** new shader and / or a new picture of the words. Runs on the WORK thread, answers on the main one */
    void set(JSONObject o, boolean menu, Bridge.Reply r) {
        if (Build.VERSION.SDK_INT < 33) { r.ok(false); return; }
        try {
            String src = o.optString("src"), img = o.optString("img"); final int n = o.optInt("n", 32);
            final RuntimeShader s = src.isEmpty() ? null : new RuntimeShader(src);
            if (s != null && menu) { s.setInputShader("words", nothing()); s.setInputShader("snap", nothing()); s.setInputShader("bar", nothing()); }
            final boolean ph = s != null && !menu && src.contains("uniform shader snap"); if (ph) s.setInputShader("snap", nothing());
            final BitmapShader p = img.isEmpty() ? null : shader(picture(img), Shader.TileMode.DECAL);
            w.post(() -> {
                try {
                    if (menu) { if (s != null) { sh2 = s; u2 = new float[n]; } if (p != null && sh2 != null) sh2.setInputShader("words", p); }
                    else { if (s != null) { sh = s; photo = ph; if (u == null || u.length != n) u = new float[n]; } if (p != null && sh != null) sh.setInputShader("icons", p); if (p != null && on) draw(); }
                    r.ok((menu ? sh2 : sh) != null);
                } catch (Throwable e) { broken(e, menu); r.ok(false); }
            });
        } catch (Throwable e) { w.post(() -> { broken(e, menu); r.ok(false); }); }
    }
    /** kept in normal memory and sent to the graphics chip ahead of time. (Unpacked straight into the chip's own memory
        it stopped the whole screen on the test phones as soon as the menu's words were drawn.) */
    private static Bitmap picture(String img) throws Exception {
        byte[] b = Base64.decode(img.substring(img.indexOf(',') + 1), 0);
        Bitmap m = BitmapFactory.decodeByteArray(b, 0, b.length); if (m == null) throw new Exception("picture"); m.prepareToDraw(); return m;
    }
    private static BitmapShader shader(Bitmap m, Shader.TileMode t) { BitmapShader s = new BitmapShader(m, t, t); if (Build.VERSION.SDK_INT >= 33) s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR); return s; }
    private static BitmapShader nothing() { return shader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP); }
    private void broken(Throwable e, boolean menu) { Log.w("nexus", "glass", e); if (menu) { on2 = false; sh2 = null; } else { on = false; sh = null; } apply(); }

    /** what is on the screen now, small and soft: the menu's glass looks through this. bar = the place of the bottom bar, kept sharp */
    void snap(Window win, float radius, Rect bar, Bridge.Reply r) {
        if (Build.VERSION.SDK_INT < 33 || sh2 == null && !(photo && sh != null) || w.getWidth() < 8 || w.getHeight() < 8) { r.ok(false); return; }
        final int k = 6; int[] at = new int[2]; w.getLocationInWindow(at);
        final Bitmap b = Bitmap.createBitmap(Math.max(1, w.getWidth() / k), Math.max(1, w.getHeight() / k), Bitmap.Config.ARGB_8888);
        final float sx = w.getWidth() / (float) b.getWidth(), sy = w.getHeight() / (float) b.getHeight();
        final Rect q = new Rect(bar); boolean has = q.intersect(0, 0, w.getWidth(), w.getHeight()) && q.width() > 2 && q.height() > 2;
        final int[] left = {has ? 2 : 1}; final Runnable half = () -> { if (--left[0] == 0) r.ok(true); };
        try {
            if (has) {
                final Bitmap c = Bitmap.createBitmap(q.width(), q.height(), Bitmap.Config.ARGB_8888);
                PixelCopy.request(win, new Rect(at[0] + q.left, at[1] + q.top, at[0] + q.right, at[1] + q.bottom), c, res -> {
                    if (res != PixelCopy.SUCCESS) { r.ok(false); return; }
                    try { BitmapShader s = shader(c, Shader.TileMode.CLAMP); Matrix m = new Matrix(); m.setTranslate(q.left, q.top); s.setLocalMatrix(m); if (sh2 != null) sh2.setInputShader("bar", s); half.run(); } catch (Throwable e) { broken(e, true); r.ok(false); }
                }, new Handler(Looper.getMainLooper()));
            }
            PixelCopy.request(win, new Rect(at[0], at[1], at[0] + w.getWidth(), at[1] + w.getHeight()), b, res -> {
                if (res != PixelCopy.SUCCESS) { Log.w("nexus", "glass snap " + res); r.ok(false); return; }
                WORK.execute(() -> {
                    soften(b, Math.max(1, Math.round(radius / k)));
                    w.post(() -> { try { BitmapShader s = shader(b, Shader.TileMode.CLAMP); Matrix m = new Matrix(); m.setScale(sx, sy); s.setLocalMatrix(m); if (sh2 != null) sh2.setInputShader("snap", s); if (photo && sh != null) sh.setInputShader("snap", s); half.run(); } catch (Throwable e) { broken(e, true); r.ok(false); } });
                });
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable e) { Log.w("nexus", "glass snap", e); r.ok(false); }
    }
    /** three box blurs one after the other look like a real soft blur */
    private static void soften(Bitmap b, int r) {
        int W = b.getWidth(), H = b.getHeight(); int[] a = new int[W * H], c = new int[W * H]; b.getPixels(a, 0, W, 0, 0, W, H);
        for (int i = 0; i < 3; i++) { box(a, c, W, H, r); box(c, a, H, W, r); }
        b.setPixels(a, 0, W, 0, 0, W, H);
    }
    private static void box(int[] in, int[] out, int W, int H, int r) {   /* along the rows; the result lies on its side */
        int n = 2 * r + 1;
        for (int y = 0; y < H; y++) {
            int o = y * W, R = 0, G = 0, B = 0;
            for (int i = -r; i <= r; i++) { int p = in[o + Math.max(0, Math.min(W - 1, i))]; R += p >> 16 & 255; G += p >> 8 & 255; B += p & 255; }
            for (int x = 0; x < W; x++) {
                out[x * H + y] = 0xff000000 | (R / n) << 16 | (G / n) << 8 | B / n;
                int p = in[o + Math.min(W - 1, x + r + 1)], q = in[o + Math.max(0, x - r)];
                R += (p >> 16 & 255) - (q >> 16 & 255); G += (p >> 8 & 255) - (q >> 8 & 255); B += (p & 255) - (q & 255);
            }
        }
    }

    /** one frame: the numbers for a shader, straight from the page's own movement. The first letter says which layer */
    void frame(String csv, boolean menu) {
        float[] v = menu ? u2 : u; if ((menu ? sh2 : sh) == null || v == null) return;
        try {
            int i = 0, a = 1, n = csv.length();
            while (a < n && i < v.length) { int b = csv.indexOf(',', a); if (b < 0) b = n; v[i++] = Float.parseFloat(csv.substring(a, b)); a = b + 1; }
            if (i < v.length) return;
            if (menu) on2 = true; else on = true;
            draw();
        } catch (Throwable e) { broken(e, menu); }
    }
    private void draw() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (on) sh.setFloatUniform("u", u);
        if (on2) sh2.setFloatUniform("u", u2);
        apply();
    }
    private void apply() {
        if (Build.VERSION.SDK_INT < 33) return;
        RenderEffect a = on && sh != null ? RenderEffect.createRuntimeShaderEffect(sh, "content") : null, b = on2 && sh2 != null ? RenderEffect.createRuntimeShaderEffect(sh2, "content") : null;
        w.setRenderEffect(b != null ? b : a);
    }

    /** the page shows its own bar again: take the glass away once that bar is really on the screen */
    void end() {
        if (!on) return; on = false;
        w.postVisualStateCallback(1, new WebView.VisualStateCallback() { @Override public void onComplete(long id) { if (!on) apply(); } });
    }
    void endMenu() { if (on2) { on2 = false; apply(); } }
    void off() { on = on2 = false; if (Build.VERSION.SDK_INT >= 31) w.setRenderEffect(null); }
}
