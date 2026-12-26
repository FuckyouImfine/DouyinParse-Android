package com.douyinparse.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.douyinparse.app.R;

/**
 * UI v1.0 兼容背景容器：使用主题背景纯色（浅色 #F5F4EF / 深色 #111116），
 * 不再绘制极光渐变或柔光。保留类名以兼容尚未进入对应批次改造的页面布局。
 */
public class AuroraBackgroundView extends View {

    private int backgroundColor;

    public AuroraBackgroundView(Context context) {
        this(context, null);
    }

    public AuroraBackgroundView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        backgroundColor = ContextCompat.getColor(context, R.color.bg);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(backgroundColor);
    }
}