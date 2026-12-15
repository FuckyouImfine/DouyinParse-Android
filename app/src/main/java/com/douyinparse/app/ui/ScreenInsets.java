package com.douyinparse.app.ui;

import android.view.View;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/** 统一处理悬浮导航与系统手势条所需的滚动留白。 */
public final class ScreenInsets {

    private ScreenInsets() {
    }

    /** 保留 XML 中配置的底部留白，并追加系统导航栏/手势条高度。 */
    public static void appendBottomInset(View view) {
        if (view == null) {
            return;
        }
        final int originalBottomPadding = view.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(view, (v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            int systemBottom = Math.max(bars.bottom, 0);
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(),
                    v.getPaddingRight(), originalBottomPadding + systemBottom);
            return insets;
        });
    }
}
