package com.douyinparse.app.ui;

import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

/** 轻量 Gaussian Blur 工具：仅在 Android 12+ 对背景层应用 RenderEffect，旧系统使用半透明玻璃回退。 */
public final class GlassBlur {

    private GlassBlur() {
    }

    public static void applyToBackground(View background, float radiusDp) {
        if (background == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        float radius = Math.max(0f, radiusDp) * background.getResources().getDisplayMetrics().density;
        if (radius <= 0f) {
            background.setRenderEffect(null);
            return;
        }
        background.setRenderEffect(RenderEffect.createBlurEffect(
                radius, radius, Shader.TileMode.CLAMP));
    }
}