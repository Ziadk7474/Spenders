package com.almadhi.nexus;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.Base64;
import android.util.Log;
import android.webkit.WebView;

import org.json.JSONObject;

/** The liquid glass bottom bar. The page itself is the picture that gets bent: the phone's graphics chip draws the
    page once, and a small shader redraws only the strip with the bar, reading the real page under it (a web page
    cannot do that). The shader text, the icons and the movement come from the page, so the look can be tuned
    without a new app. Android 13 and newer; older phones keep the web bar. */
final class Glass {
    static boolean can() { return Build.VERSION.SDK_INT >= 33; }
    private final WebView w;
    private RuntimeShader sh;
    private float[] u;
    private boolean on;

    Glass(WebView w) { this.w = w; }

    /** new shader and / or a new picture of the icons */
    boolean set(JSONObject o) {
        if (!can()) return false;
        try {
            String src = o.optString("src");
            if (!src.isEmpty()) { sh = new RuntimeShader(src); int n = o.optInt("n", 32); if (u == null || u.length != n) u = new float[n]; }
            String img = o.optString("img");
            if (!img.isEmpty()) {
                byte[] b = Base64.decode(img.substring(img.indexOf(',') + 1), 0);
                Bitmap m = BitmapFactory.decodeByteArray(b, 0, b.length); if (m == null || sh == null) return false;
                BitmapShader s = new BitmapShader(m, Shader.TileMode.DECAL, Shader.TileMode.DECAL); s.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                sh.setInputShader("icons", s);
                if (on) draw();
            }
            return sh != null;
        } catch (Throwable e) { Log.w("nexus", "glass", e); off(); sh = null; return false; }
    }

    /** one frame: the numbers for the shader, straight from the page's own movement */
    void frame(String csv) {
        if (sh == null || u == null) return;
        try {
            int i = 0, a = 0, n = csv.length();
            while (a < n && i < u.length) { int b = csv.indexOf(',', a); if (b < 0) b = n; u[i++] = Float.parseFloat(csv.substring(a, b)); a = b + 1; }
            if (i < u.length) return;
            on = true; draw();
        } catch (Throwable e) { Log.w("nexus", "glass", e); off(); }
    }
    private void draw() {
        if (!can()) return;
        sh.setFloatUniform("u", u);
        w.setRenderEffect(RenderEffect.createRuntimeShaderEffect(sh, "content"));
    }

    /** the page shows its own bar again: take the glass away once that bar is really on the screen */
    void end() {
        if (!on) return; on = false;
        w.postVisualStateCallback(1, new WebView.VisualStateCallback() { @Override public void onComplete(long id) { if (!on) off(); } });
    }
    private void off() { on = false; if (Build.VERSION.SDK_INT >= 31) w.setRenderEffect(null); }
}
