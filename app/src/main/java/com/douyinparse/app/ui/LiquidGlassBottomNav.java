package com.douyinparse.app.ui;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;

import com.douyinparse.app.R;

/**
 * 三栏悬浮导航的液态玻璃容器。
 *
 * <p>导航结构、子 View ID 和 Fragment 切换仍由 Activity 负责；本类只负责：
 * 采样导航下方的页面内容、绘制玻璃层次、移动选中胶囊以及颜色/按压动画。</p>
 */
public class LiquidGlassBottomNav extends LinearLayout
        implements ViewTreeObserver.OnScrollChangedListener {

    private static final String TAG = "LiquidGlassNav";
    private static final float BACKDROP_SCALE = 0.5f;

    private static final int[] LABEL_IDS = {
            R.id.nav_parse_label, R.id.nav_history_label, R.id.nav_settings_label
    };
    private static final int[] ICON_IDS = {
            R.id.nav_parse_icon, R.id.nav_history_icon, R.id.nav_settings_icon
    };

    private final float density;
    private final float outerRadius;
    private final float pillRadius;
    private final int outerTintColor;
    private final int pillTintColor;
    private final int edgeColor;
    private final int pillEdgeColor;
    private final int fallbackOuterColor;
    private final int fallbackPillColor;
    private final int backgroundColor;

    private final RectF outerRect = new RectF();
    private final RectF pillRect = new RectF();
    private final Path clipPath = new Path();
    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @Nullable
    private View backdropSource;
    @Nullable
    private Bitmap backdropBitmap;
    @Nullable
    private Canvas backdropCanvas;
    @Nullable
    private BackdropPainter painter;

    private final int[] navLocation = new int[2];
    private final int[] sourceLocation = new int[2];

    private int selectedIndex = 0;
    private boolean pillInitialized;
    private boolean observersAdded;
    private boolean captureScheduled;

    private final OnLayoutChangeListener sourceLayoutListener =
            (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom) {
                    scheduleCapture();
                }
            };

    @Nullable
    private ValueAnimator pillAnimator;
    @Nullable
    private ValueAnimator colorAnimator;

    public LiquidGlassBottomNav(Context context) {
        this(context, null);
    }

    public LiquidGlassBottomNav(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LiquidGlassBottomNav(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        outerRadius = dp(28f);
        pillRadius = dp(21f);

        outerTintColor = ContextCompat.getColor(context, R.color.liquid_outer_tint);
        pillTintColor = ContextCompat.getColor(context, R.color.liquid_pill_tint);
        edgeColor = ContextCompat.getColor(context, R.color.liquid_edge);
        pillEdgeColor = ContextCompat.getColor(context, R.color.liquid_pill_edge);
        fallbackOuterColor = ContextCompat.getColor(context, R.color.tabbar_solid);
        fallbackPillColor = ContextCompat.getColor(context, R.color.tab_pill);
        backgroundColor = ContextCompat.getColor(context, R.color.bg);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, getWidth(), getHeight(), outerRadius);
            }
        });
    }

    /** 指定需要被采样的下层页面容器。 */
    public void setBackdropSource(@Nullable View source) {
        removeObservers();
        if (backdropSource != null) {
            backdropSource.removeOnLayoutChangeListener(sourceLayoutListener);
        }
        backdropSource = source;
        if (backdropSource != null && isAttachedToWindow()) {
            backdropSource.removeOnLayoutChangeListener(sourceLayoutListener);
            backdropSource.addOnLayoutChangeListener(sourceLayoutListener);
        }
        addObservers();
        refreshBackdrop();
    }

    /** 页面切换、图片加载或布局变化后可主动请求一次采样。 */
    public void refreshBackdrop() {
        scheduleCapture();
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate) {
        if (index < 0 || index >= getChildCount()) {
            return;
        }
        selectedIndex = index;
        updateSelectedStates();
        startColorAnimation(animate);

        if (getWidth() > 0) {
            View child = getChildAt(index);
            if (child != null) {
                if (!pillInitialized || !animate) {
                    snapPill(child);
                } else {
                    animatePillTo(child);
                    playIconPop(child);
                }
            }
        } else {
            pillInitialized = false;
        }
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (backdropSource != null) {
            backdropSource.removeOnLayoutChangeListener(sourceLayoutListener);
            backdropSource.addOnLayoutChangeListener(sourceLayoutListener);
        }
        addObservers();
        refreshBackdrop();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeObservers();
        removeCallbacks(captureRunnable);
        captureScheduled = false;
        if (backdropSource != null) {
            backdropSource.removeOnLayoutChangeListener(sourceLayoutListener);
        }
        releaseBackdrop();
        if (pillAnimator != null) {
            pillAnimator.cancel();
        }
        if (colorAnimator != null) {
            colorAnimator.cancel();
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        outerRect.set(0f, 0f, w, h);
        pillInitialized = false;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        outerRect.set(0f, 0f, getWidth(), getHeight());
        if (selectedIndex >= 0 && selectedIndex < getChildCount()) {
            View child = getChildAt(selectedIndex);
            boolean pillAnimating = pillAnimator != null && pillAnimator.isRunning();
            if (child != null && (!pillInitialized || changed || !pillAnimating)) {
                snapPill(child);
            }
        }
        refreshBackdrop();
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        drawGlassSurface(canvas, outerRect, outerRadius, false);
        if (pillInitialized && pillRect.width() > 0f && pillRect.height() > 0f) {
            drawGlassSurface(canvas, pillRect, pillRadius, true);
        }
        super.dispatchDraw(canvas);
    }

    @Override
    public void onScrollChanged() {
        // 仅在真实滚动事件发生时采样，不在每次 PreDraw 中持续截图。
        scheduleCapture();
    }

    private void addObservers() {
        if (observersAdded || backdropSource == null) {
            return;
        }
        ViewTreeObserver observer = backdropSource.getViewTreeObserver();
        if (!observer.isAlive()) {
            return;
        }
        observer.addOnScrollChangedListener(this);
        observersAdded = true;
    }

    private void removeObservers() {
        if (!observersAdded || backdropSource == null) {
            observersAdded = false;
            return;
        }
        ViewTreeObserver observer = backdropSource.getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnScrollChangedListener(this);
        }
        observersAdded = false;
    }

    private final Runnable captureRunnable = () -> {
        captureScheduled = false;
        captureBackdrop();
    };

    private void scheduleCapture() {
        if (!isAttachedToWindow() || captureScheduled) {
            return;
        }
        captureScheduled = true;
        postOnAnimation(captureRunnable);
    }

    private void releaseBackdrop() {
        if (backdropBitmap != null && !backdropBitmap.isRecycled()) {
            backdropBitmap.recycle();
        }
        backdropBitmap = null;
        backdropCanvas = null;
        painter = null;
    }

    /**
     * 直接把下层 Fragment 容器绘制到低分辨率 Bitmap。
     * bottom_nav 是 container 的兄弟节点，因此不会把导航自身采样进去。
     */
    private void captureBackdrop() {
        if (!isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        if (backdropSource == null || backdropSource.getWidth() <= 0
                || backdropSource.getHeight() <= 0) {
            return;
        }

        int width = getWidth();
        int height = getHeight();
        int bitmapWidth = Math.max(1, Math.round(width * BACKDROP_SCALE));
        int bitmapHeight = Math.max(1, Math.round(height * BACKDROP_SCALE));

        try {
            if (backdropBitmap == null
                    || backdropBitmap.getWidth() != bitmapWidth
                    || backdropBitmap.getHeight() != bitmapHeight) {
                if (backdropBitmap != null && !backdropBitmap.isRecycled()) {
                    backdropBitmap.recycle();
                }
                backdropBitmap = Bitmap.createBitmap(
                        bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
                backdropCanvas = new Canvas(backdropBitmap);
            }

            Canvas canvas = backdropCanvas;
            if (canvas == null) {
                return;
            }

            float scaleX = (float) bitmapWidth / width;
            float scaleY = (float) bitmapHeight / height;

            getLocationInWindow(navLocation);
            backdropSource.getLocationInWindow(sourceLocation);
            float dx = navLocation[0] - sourceLocation[0];
            float dy = navLocation[1] - sourceLocation[1];

            int saveCount = canvas.save();
            canvas.scale(scaleX, scaleY);
            outerRect.set(0f, 0f, width, height);
            clipPath.reset();
            clipPath.addRoundRect(outerRect, outerRadius, outerRadius, Path.Direction.CW);
            canvas.clipPath(clipPath);
            canvas.drawColor(backgroundColor);
            canvas.translate(-dx, -dy);
            backdropSource.draw(canvas);
            canvas.restoreToCount(saveCount);

            if (painter == null) {
                painter = createPainter();
            }
            try {
                painter.setBitmap(backdropBitmap, width, height);
            } catch (Throwable shaderError) {
                Log.w(TAG, "Hardware glass painter unavailable, using sampled fallback",
                        shaderError);
                painter = new SimplePainter(density, outerTintColor, pillTintColor);
                painter.setBitmap(backdropBitmap, width, height);
            }
            invalidate();
        } catch (Throwable error) {
            // 软件绘制个别硬件 View 失败时不能影响导航点击和 Fragment 业务。
            Log.w(TAG, "Backdrop capture failed", error);
        }
    }

    private BackdropPainter createPainter() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return new AgslPainter(density, outerTintColor, pillTintColor);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return new BlurPainter(density, outerTintColor, pillTintColor);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Advanced glass painter unavailable", error);
        }
        return new SimplePainter(density, outerTintColor, pillTintColor);
    }

    private void drawGlassSurface(Canvas canvas, RectF rect, float radius, boolean selected) {
        if (rect == null || rect.width() <= 0f || rect.height() <= 0f) {
            return;
        }

        int saveCount = canvas.save();
        clipPath.reset();
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(clipPath);

        if (backdropBitmap != null && painter != null) {
            painter.paint(canvas, rect, radius, selected);
        } else {
            fallbackPaint.setColor(selected ? fallbackPillColor : fallbackOuterColor);
            canvas.drawRoundRect(rect, radius, radius, fallbackPaint);
        }
        canvas.restoreToCount(saveCount);

        strokePaint.setColor(selected ? pillEdgeColor : edgeColor);
        strokePaint.setStrokeWidth(dp(selected ? 1.1f : 0.9f));
        canvas.drawRoundRect(rect, radius, radius, strokePaint);
    }

    private void updateSelectedStates() {
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).setSelected(i == selectedIndex);
        }
    }

    private void startColorAnimation(boolean animate) {
        int selectedColor = ContextCompat.getColor(getContext(), R.color.brand);
        int normalColor = ContextCompat.getColor(getContext(), R.color.ink_3);

        if (colorAnimator != null) {
            colorAnimator.cancel();
        }

        if (!animate) {
            for (int i = 0; i < LABEL_IDS.length; i++) {
                applyItemColor(i, i == selectedIndex ? selectedColor : normalColor);
            }
            return;
        }

        final int[] labelStart = new int[LABEL_IDS.length];
        final int[] iconStart = new int[ICON_IDS.length];
        for (int i = 0; i < LABEL_IDS.length; i++) {
            TextView label = findViewById(LABEL_IDS[i]);
            ImageView icon = findViewById(ICON_IDS[i]);
            labelStart[i] = label != null ? label.getCurrentTextColor() : normalColor;
            iconStart[i] = icon != null && icon.getImageTintList() != null
                    ? icon.getImageTintList().getDefaultColor() : normalColor;
        }

        colorAnimator = ValueAnimator.ofFloat(0f, 1f);
        colorAnimator.setDuration(220L);
        colorAnimator.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        colorAnimator.addUpdateListener(animation -> {
            float fraction = (float) animation.getAnimatedValue();
            ArgbEvaluator evaluator = new ArgbEvaluator();
            for (int i = 0; i < LABEL_IDS.length; i++) {
                int target = i == selectedIndex ? selectedColor : normalColor;
                int labelColor = (Integer) evaluator.evaluate(fraction, labelStart[i], target);
                int iconColor = (Integer) evaluator.evaluate(fraction, iconStart[i], target);
                applyItemColor(i, labelColor, iconColor);
            }
        });
        colorAnimator.start();
    }

    private void applyItemColor(int index, int color) {
        applyItemColor(index, color, color);
    }

    private void applyItemColor(int index, int labelColor, int iconColor) {
        TextView label = findViewById(LABEL_IDS[index]);
        ImageView icon = findViewById(ICON_IDS[index]);
        if (label != null) {
            label.setTextColor(labelColor);
        }
        if (icon != null) {
            icon.setImageTintList(ColorStateList.valueOf(iconColor));
        }
    }

    private void snapPill(View child) {
        pillRect.set(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
        pillInitialized = true;
        invalidate();
    }

    private void animatePillTo(View child) {
        if (pillAnimator != null) {
            pillAnimator.cancel();
        }
        final float startLeft = pillRect.left;
        final float targetLeft = child.getLeft();
        final int top = child.getTop();
        final int bottom = child.getBottom();
        final int width = child.getWidth();

        if (Math.abs(targetLeft - startLeft) < 1f) {
            snapPill(child);
            return;
        }

        pillAnimator = ValueAnimator.ofFloat(startLeft, targetLeft);
        pillAnimator.setDuration(320L);
        pillAnimator.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        pillAnimator.addUpdateListener(animation -> {
            float left = (float) animation.getAnimatedValue();
            pillRect.set(left, top, left + width, bottom);
            invalidate();
        });
        pillAnimator.start();
    }

    private void playIconPop(View selectedItem) {
        ImageView icon = selectedItem.findViewById(ICON_IDS[selectedIndex]);
        if (icon == null) {
            return;
        }
        icon.animate().cancel();
        icon.setScaleX(0.9f);
        icon.setScaleY(0.9f);
        icon.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(280L)
                .setInterpolator(new OvershootInterpolator(0.75f))
                .start();
    }

    private float dp(float value) {
        return value * density;
    }

    private interface BackdropPainter {
        void setBitmap(Bitmap bitmap, int width, int height);

        void paint(Canvas canvas, RectF rect, float radius, boolean selected);
    }

    /** API 26-30：低分辨率采样本身形成柔化，再叠加轻量玻璃色层。 */
    private static final class SimplePainter implements BackdropPainter {
        private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();
        private final float density;
        private final int outerTint;
        private final int pillTint;
        private BitmapShader shader;
        private Bitmap sourceBitmap;
        private int width;
        private int height;

        SimplePainter(float density, int outerTint, int pillTint) {
            this.density = density;
            this.outerTint = outerTint;
            this.pillTint = pillTint;
        }

        @Override
        public void setBitmap(Bitmap bitmap, int width, int height) {
            this.width = width;
            this.height = height;
            if (sourceBitmap != bitmap) {
                sourceBitmap = bitmap;
                shader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                imagePaint.setShader(shader);
            }
            matrix.setScale((float) width / bitmap.getWidth(),
                    (float) height / bitmap.getHeight());
            shader.setLocalMatrix(matrix);
        }

        @Override
        public void paint(Canvas canvas, RectF rect, float radius, boolean selected) {
            canvas.drawRect(rect, imagePaint);
            tintPaint.setColor(selected ? pillTint : outerTint);
            canvas.drawRoundRect(rect, radius, radius, tintPaint);
        }
    }

    /** API 31-32：使用 RenderEffect 做 GPU 高斯模糊。 */
    @RequiresApi(Build.VERSION_CODES.S)
    private static final class BlurPainter implements BackdropPainter {
        private final float density;
        private final int outerTint;
        private final int pillTint;
        private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();

        private RenderNode renderNode;
        private RenderEffect blurEffect;
        private BitmapShader bitmapShader;
        private Bitmap sourceBitmap;
        private int width;
        private int height;

        BlurPainter(float density, int outerTint, int pillTint) {
            this.density = density;
            this.outerTint = outerTint;
            this.pillTint = pillTint;
        }

        @Override
        public void setBitmap(Bitmap bitmap, int width, int height) {
            this.width = width;
            this.height = height;
            if (sourceBitmap != bitmap) {
                sourceBitmap = bitmap;
                bitmapShader = new BitmapShader(
                        bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                imagePaint.setShader(bitmapShader);
            }
            matrix.setScale((float) width / bitmap.getWidth(),
                    (float) height / bitmap.getHeight());
            bitmapShader.setLocalMatrix(matrix);

            if (renderNode == null) {
                renderNode = new RenderNode("liquid-nav-blur");
                // 适度高斯模糊：让导航下方文字与图片柔化，但仍保留背景辨识度。
                blurEffect = RenderEffect.createBlurEffect(
                        7.0f * density, 7.0f * density, Shader.TileMode.CLAMP);
                renderNode.setRenderEffect(blurEffect);
            }
            renderNode.setPosition(0, 0, width, height);

            Canvas recording = renderNode.beginRecording();
            recording.drawRect(0f, 0f, width, height, imagePaint);
            renderNode.endRecording();
        }

        @Override
        public void paint(Canvas canvas, RectF rect, float radius, boolean selected) {
            if (renderNode != null && width > 0 && height > 0) {
                canvas.drawRenderNode(renderNode);
            }
            tintPaint.setColor(selected ? pillTint : outerTint);
            canvas.drawRoundRect(rect, radius, radius, tintPaint);
        }
    }

    /** API 33+：RenderEffect 模糊后接入轻量 AGSL Lens、饱和度与边缘高光。 */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private static final class AgslPainter implements BackdropPainter {
        private static final String GLASS_SHADER = """
                uniform shader uImage;
                uniform float2 uCenter;
                uniform float2 uHalfSize;
                uniform float uRadius;
                uniform float uRefraction;
                uniform float uDepth;
                uniform float4 uTint;
                uniform float uHighlight;

                float sdRoundRect(float2 p, float2 halfSize, float r) {
                    float2 q = abs(p) - halfSize + r;
                    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
                }

                half4 main(float2 fragCoord) {
                    float2 p = fragCoord - uCenter;
                    float d = sdRoundRect(p, uHalfSize, uRadius);

                    float eps = 1.35;
                    float dx = sdRoundRect(p + float2(eps, 0.0), uHalfSize, uRadius)
                            - sdRoundRect(p - float2(eps, 0.0), uHalfSize, uRadius);
                    float dy = sdRoundRect(p + float2(0.0, eps), uHalfSize, uRadius)
                            - sdRoundRect(p - float2(0.0, eps), uHalfSize, uRadius);
                    float2 normal = normalize(float2(dx, dy) + float2(0.0001));

                    // 折射峰值放在玻璃边缘内侧，避免边缘采样突然跳变。
                    float innerRamp = smoothstep(-uDepth, -uDepth * 0.24, d);
                    float outerRamp = 1.0 - smoothstep(-uDepth * 0.24, 0.0, d);
                    float bend = innerRamp * outerRamp * uRefraction;
                    float2 sampleCoord = fragCoord - normal * bend;

                    float3 color = uImage.eval(sampleCoord).rgb;
                    float luma = dot(color, float3(0.2126, 0.7152, 0.0722));
                    color = mix(float3(luma), color, 1.12);
                    color = mix(color, uTint.rgb, uTint.a);

                    float edge = exp(-pow((d + 0.55) / 1.55, 2.0));
                    float ndl = dot(normal, normalize(float2(-0.45, -0.82)));
                    float light = 0.62 + 0.38 * max(ndl, 0.0);
                    color += edge * uHighlight * light;

                    float sheenCoord = (fragCoord.x * 0.85 + fragCoord.y * 1.35)
                            / max(uHalfSize.y, 1.0);
                    float sheen = exp(-pow((sheenCoord - 1.15) * 2.4, 2.0)) * 0.018;
                    color += sheen * uHighlight;

                    float coverage = 1.0 - smoothstep(-0.65, 0.8, d);
                    return half4(clamp(color, 0.0, 1.0), coverage);
                }
                """;

        private static final class GlassLayer {
            RenderNode node;
            RuntimeShader shader;
        }

        private final float density;
        private final int outerTint;
        private final int pillTint;
        private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Matrix matrix = new Matrix();
        private final float[] tintValues = new float[4];

        private BitmapShader bitmapShader;
        private Bitmap sourceBitmap;
        private GlassLayer outerLayer;
        private GlassLayer pillLayer;
        private int width;
        private int height;

        AgslPainter(float density, int outerTint, int pillTint) {
            this.density = density;
            this.outerTint = outerTint;
            this.pillTint = pillTint;
        }

        @Override
        public void setBitmap(Bitmap bitmap, int width, int height) {
            this.width = width;
            this.height = height;
            if (sourceBitmap != bitmap) {
                sourceBitmap = bitmap;
                bitmapShader = new BitmapShader(
                        bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            }
            matrix.setScale((float) width / bitmap.getWidth(),
                    (float) height / bitmap.getHeight());
            bitmapShader.setLocalMatrix(matrix);
            imagePaint.setShader(bitmapShader);

            outerLayer = ensureLayer(outerLayer, bitmap);
            pillLayer = ensureLayer(pillLayer, bitmap);
            recordLayer(outerLayer);
            recordLayer(pillLayer);
        }

        private GlassLayer ensureLayer(GlassLayer existing, Bitmap bitmap) {
            GlassLayer layer = existing;
            if (layer == null) {
                layer = new GlassLayer();
                layer.shader = new RuntimeShader(GLASS_SHADER);
                // 先对采样背景做高斯模糊，再交给 Lens Shader 做轻微折射。
                // 10dp 是中等强度，避免文字细节过度扩散。
                RenderEffect blur = RenderEffect.createBlurEffect(
                        dp(10f), dp(10f), Shader.TileMode.CLAMP);
                RenderEffect lens = RenderEffect.createRuntimeShaderEffect(
                        layer.shader, "uImage");
                RenderEffect chain = RenderEffect.createChainEffect(lens, blur);
                layer.node = new RenderNode("liquid-glass-lens");
                layer.node.setRenderEffect(chain);
            }
            layer.node.setPosition(0, 0, width, height);
            return layer;
        }

        private void recordLayer(GlassLayer layer) {
            Canvas recording = layer.node.beginRecording();
            recording.drawRect(0f, 0f, width, height, imagePaint);
            layer.node.endRecording();
        }

        @Override
        public void paint(Canvas canvas, RectF rect, float radius, boolean selected) {
            GlassLayer layer = selected ? pillLayer : outerLayer;
            if (layer == null || width <= 0 || height <= 0) {
                return;
            }

            int tint = selected ? pillTint : outerTint;
            tintValues[0] = Color.red(tint) / 255f;
            tintValues[1] = Color.green(tint) / 255f;
            tintValues[2] = Color.blue(tint) / 255f;
            tintValues[3] = Color.alpha(tint) / 255f;

            layer.shader.setFloatUniform("uCenter", rect.centerX(), rect.centerY());
            layer.shader.setFloatUniform("uHalfSize", rect.width() / 2f, rect.height() / 2f);
            layer.shader.setFloatUniform("uRadius", radius);
            layer.shader.setFloatUniform("uRefraction", dp(selected ? 2.0f : 1.55f));
            layer.shader.setFloatUniform("uDepth", dp(10f));
            layer.shader.setFloatUniform("uTint", tintValues);
            layer.shader.setFloatUniform("uHighlight", selected ? 0.085f : 0.055f);

            canvas.drawRenderNode(layer.node);
        }

        private float dp(float value) {
            return value * density;
        }
    }
}
