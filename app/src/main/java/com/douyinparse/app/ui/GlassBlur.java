package com.douyinparse.app.ui;

import android.os.Build;
import android.view.View;

/**
 * UI v1.0：禁用背景高斯模糊。保留空实现以兼容尚未进入对应批次改造的 Activity 调用，
 * 如视图上遗留 RenderEffect 则主动清除，确保不会出现毛玻璃效果。
 */
public final class GlassBlur {

    private GlassBlur() {
    }

    public static void applyToBackground(View background, float radiusDp) {
        if (background == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            background.setRenderEffect(null);
        }
    }
}