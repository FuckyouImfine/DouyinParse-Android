package com.douyinparse.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

/**
 * iOS 26 风格的极光渐变背景：淡紫 → 浅蓝 → 蜜桃，加两团柔光。
 * 用代码绘制，避免大图资源，也保证任意屏幕比例都不会拉伸。
 */
public class AuroraBackgroundView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private LinearGradient base;
    private RadialGradient purpleGlow;
    private RadialGradient blueGlow;
    private RadialGradient peachGlow;

    public AuroraBackgroundView(Context context) {
        this(context, null);
    }

    public AuroraBackgroundView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            return;
        }
        base = new LinearGradient(0, 0, 0, h,
                new int[]{Color.rgb(247, 246, 252), Color.rgb(244, 243, 250)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        purpleGlow = new RadialGradient(
                -w * 0.18f, h * 0.34f, w * 0.62f,
                new int[]{0x8C9A8BFF, 0x009A8BFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        blueGlow = new RadialGradient(
                w * 1.02f, h * 0.10f, w * 0.52f,
                new int[]{0x7AD8EEFF, 0x00D8EEFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        peachGlow = new RadialGradient(
                w * 0.55f, h * 1.02f, w * 0.66f,
                new int[]{0x80FFE0D3, 0x00FFE0D3},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        if (base == null) {
            onSizeChanged(w, h, 0, 0);
        }
        paint.setShader(base);
        canvas.drawRect(0, 0, w, h, paint);

        paint.setShader(purpleGlow);
        canvas.drawCircle(-w * 0.18f, h * 0.34f, w * 0.62f, paint);

        paint.setShader(blueGlow);
        canvas.drawCircle(w * 1.02f, h * 0.10f, w * 0.52f, paint);

        paint.setShader(peachGlow);
        canvas.drawCircle(w * 0.55f, h * 1.02f, w * 0.66f, paint);
        paint.setShader(null);
    }
}