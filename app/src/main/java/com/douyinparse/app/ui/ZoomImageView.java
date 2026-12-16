package com.douyinparse.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.core.view.GestureDetectorCompat;

/**
 * 图集预览页专用图片控件：Fit Center、双指缩放、双击缩放、放大后拖动和初始态下滑关闭。
 * 水平翻页仍交给外层 RecyclerView，避免在未缩放时抢走左右滑动手势。
 */
public class ZoomImageView extends AppCompatImageView {

    public interface DismissListener {
        void onDismissDrag(float progress);

        void onDismissCancel();

        void onDismissConfirmed();
    }

    /** 缩放倍率变化回调，供预览页显示放大态顶部胶囊并隐藏其余控制层。 */
    public interface ZoomListener {
        void onZoomChanged(float zoomFactor);
    }

    /** 单击回调（不干扰双击缩放），供实况视频切换播放/暂停。 */
    public interface TapListener {
        void onSingleTapConfirmed();
    }

    private static final float MAX_ZOOM_FACTOR = 4f;
    private static final float DOUBLE_TAP_ZOOM = 2f;

    private final Matrix imageMatrix = new Matrix();
    private final int touchSlop;

    private ScaleGestureDetector scaleDetector;
    private GestureDetectorCompat gestureDetector;
    private VelocityTracker velocityTracker;
    private ValueAnimator transformAnimator;

    private float baseScale = 1f;
    private float minScale = 1f;
    private float maxScale = 4f;
    private float scale = 1f;
    private float transX;
    private float transY;

    private float downX;
    private float downY;
    private float lastX;
    private float lastY;
    private float dragStartY;
    private int touchMode = MODE_NONE;

    private static final int MODE_NONE = 0;
    private static final int MODE_UNDECIDED = 1;
    private static final int MODE_PAGER = 2;
    private static final int MODE_PAN = 3;
    private static final int MODE_DISMISS = 4;
    private static final int MODE_PINCH = 5;

    @Nullable
    private DismissListener dismissListener;

    @Nullable
    private ZoomListener zoomListener;

    @Nullable
    private TapListener tapListener;

    public ZoomImageView(@NonNull Context context) {
        this(context, null);
    }

    public ZoomImageView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setScaleType(ScaleType.MATRIX);
        setBackgroundColor(0xFF000000);
        initGestures(context);
    }

    public void setDismissListener(@Nullable DismissListener listener) {
        dismissListener = listener;
    }

    public void setZoomListener(@Nullable ZoomListener listener) {
        zoomListener = listener;
        notifyZoomChanged();
    }

    public void setTapListener(@Nullable TapListener listener) {
        tapListener = listener;
    }

    private void initGestures(Context context) {
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        gestureDetector = new GestureDetectorCompat(context, new GestureListener());
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        resetZoom();
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        post(this::resetZoom);
    }

    /** 切换图片或页面回到稳定状态时调用，恢复 Fit Center 和位移。 */
    public void resetZoom() {
        if (transformAnimator != null && transformAnimator.isRunning()) {
            transformAnimator.cancel();
        }
        setTranslationY(0f);
        setTranslationX(0f);
        setAlpha(1f);
        setScaleX(1f);
        setScaleY(1f);
        resetBaseMatrix();
    }

    private void resetBaseMatrix() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() <= 0 || getHeight() <= 0) {
            baseScale = 1f;
            scale = 1f;
            notifyZoomChanged();
            return;
        }
        float drawableWidth = drawable.getIntrinsicWidth();
        float drawableHeight = drawable.getIntrinsicHeight();
        if (drawableWidth <= 0 || drawableHeight <= 0) {
            return;
        }

        baseScale = Math.min(getWidth() / drawableWidth, getHeight() / drawableHeight);
        minScale = baseScale;
        maxScale = baseScale * MAX_ZOOM_FACTOR;
        scale = baseScale;
        transX = (getWidth() - drawableWidth * scale) / 2f;
        transY = (getHeight() - drawableHeight * scale) / 2f;
        applyMatrix();
        notifyZoomChanged();
    }

    private void applyMatrix() {
        imageMatrix.reset();
        imageMatrix.postScale(scale, scale);
        imageMatrix.postTranslate(transX, transY);
        setImageMatrix(imageMatrix);
    }

    private void notifyZoomChanged() {
        if (zoomListener != null) {
            float factor = baseScale > 0f && scale > 0f ? scale / baseScale : 1f;
            zoomListener.onZoomChanged(factor);
        }
    }

    private boolean isZoomed() {
        return scale > baseScale * 1.02f;
    }

    private float centeredX(float targetScale) {
        Drawable d = getDrawable();
        if (d == null) {
            return 0f;
        }
        return (getWidth() - d.getIntrinsicWidth() * targetScale) / 2f;
    }

    private float centeredY(float targetScale) {
        Drawable d = getDrawable();
        if (d == null) {
            return 0f;
        }
        return (getHeight() - d.getIntrinsicHeight() * targetScale) / 2f;
    }

    private void clampTranslation() {
        transX = clampPositionX(scale, transX);
        transY = clampPositionY(scale, transY);
    }

    private float clampPositionX(float targetScale, float x) {
        Drawable d = getDrawable();
        if (d == null) {
            return x;
        }
        float contentWidth = d.getIntrinsicWidth() * targetScale;
        if (contentWidth <= getWidth()) {
            return centeredX(targetScale);
        }
        return clamp(x, getWidth() - contentWidth, 0f);
    }

    private float clampPositionY(float targetScale, float y) {
        Drawable d = getDrawable();
        if (d == null) {
            return y;
        }
        float contentHeight = d.getIntrinsicHeight() * targetScale;
        if (contentHeight <= getHeight()) {
            return centeredY(targetScale);
        }
        return clamp(y, getHeight() - contentHeight, 0f);
    }

    private float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
        velocityTracker.addMovement(event);

        gestureDetector.onTouchEvent(event);
        if (!scaleDetector.isInProgress()) {
            scaleDetector.onTouchEvent(event);
        }

        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                cancelTransformAnimation();
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                dragStartY = 0f;
                touchMode = MODE_UNDECIDED;
                getParent().requestDisallowInterceptTouchEvent(false);
                break;

            case MotionEvent.ACTION_POINTER_DOWN:
                touchMode = MODE_PINCH;
                getParent().requestDisallowInterceptTouchEvent(true);
                break;

            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() >= 2 || scaleDetector.isInProgress()) {
                    touchMode = MODE_PINCH;
                    break;
                }

                float x = event.getX();
                float y = event.getY();
                float dx = x - lastX;
                float dy = y - lastY;

                if (touchMode == MODE_UNDECIDED) {
                    float totalDistance = (float) Math.hypot(x - downX, y - downY);
                    if (totalDistance > touchSlop) {
                        if (isZoomed()) {
                            touchMode = MODE_PAN;
                        } else if (Math.abs(y - downY) > Math.abs(x - downX) && y > downY) {
                            touchMode = MODE_DISMISS;
                            dragStartY = getTranslationY();
                        } else {
                            touchMode = MODE_PAGER;
                        }
                    }
                }

                if (touchMode == MODE_PAN) {
                    transX += dx;
                    transY += dy;
                    clampTranslation();
                    applyMatrix();
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else if (touchMode == MODE_DISMISS) {
                    float dragY = Math.max(0f, dragStartY + (y - downY));
                    setTranslationY(dragY);
                    float progress = clamp(dragY / (getHeight() * 0.38f), 0f, 1f);
                    setScaleX(1f - progress * 0.05f);
                    setScaleY(1f - progress * 0.05f);
                    if (dismissListener != null) {
                        dismissListener.onDismissDrag(progress);
                    }
                    getParent().requestDisallowInterceptTouchEvent(true);
                }

                lastX = x;
                lastY = y;
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (touchMode == MODE_DISMISS) {
                    velocityTracker.computeCurrentVelocity(1000);
                    float velocityY = velocityTracker.getYVelocity();
                    float threshold = getHeight() * 0.22f;
                    if (action == MotionEvent.ACTION_UP
                            && (getTranslationY() > threshold || velocityY > 900f)) {
                        confirmDismiss();
                    } else {
                        cancelDismissDrag();
                    }
                } else if (touchMode == MODE_PAN) {
                    clampTranslation();
                    applyMatrix();
                }
                touchMode = MODE_NONE;
                getParent().requestDisallowInterceptTouchEvent(false);
                recycleVelocityTracker();
                break;

            default:
                break;
        }

        return true;
    }

    private void confirmDismiss() {
        cancelTransformAnimation();
        float targetY = getHeight() * 1.15f;
        animate()
                .translationY(targetY)
                .alpha(0f)
                .setDuration(220)
                .withEndAction(() -> {
                    if (dismissListener != null) {
                        dismissListener.onDismissConfirmed();
                    }
                })
                .start();
    }

    private void cancelDismissDrag() {
        animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200)
                .start();
        if (dismissListener != null) {
            dismissListener.onDismissCancel();
        }
    }

    private void animateTo(float targetScale, float targetX, float targetY) {
        cancelTransformAnimation();
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(220);
        float startScale = scale;
        float startX = transX;
        float startY = transY;
        animator.addUpdateListener(animation -> {
            float p = (float) animation.getAnimatedValue();
            scale = startScale + (targetScale - startScale) * p;
            transX = startX + (targetX - startX) * p;
            transY = startY + (targetY - startY) * p;
            applyMatrix();
            notifyZoomChanged();
        });
        animator.start();
        transformAnimator = animator;
    }

    private void cancelTransformAnimation() {
        if (transformAnimator != null && transformAnimator.isRunning()) {
            transformAnimator.cancel();
        }
        animate().cancel();
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScaleBegin(@NonNull ScaleGestureDetector detector) {
            touchMode = MODE_PINCH;
            getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }

        @Override
        public boolean onScale(@NonNull ScaleGestureDetector detector) {
            float focusX = detector.getFocusX();
            float focusY = detector.getFocusY();
            float oldScale = scale;
            scale = clamp(scale * detector.getScaleFactor(), minScale, maxScale);
            float ratio = scale / oldScale;

            transX = focusX - (focusX - transX) * ratio;
            transY = focusY - (focusY - transY) * ratio;
            clampTranslation();
            applyMatrix();
            notifyZoomChanged();
            return true;
        }

        @Override
        public void onScaleEnd(@NonNull ScaleGestureDetector detector) {
            getParent().requestDisallowInterceptTouchEvent(false);
            if (scale <= baseScale * 1.02f) {
                animateTo(baseScale, centeredX(baseScale), centeredY(baseScale));
            }
        }
    }

    private class GestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(@NonNull MotionEvent e) {
            return true;
        }

        @Override
        public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
            if (tapListener != null) {
                tapListener.onSingleTapConfirmed();
            }
            return true;
        }

        @Override
        public boolean onDoubleTap(@NonNull MotionEvent e) {
            if (isZoomed()) {
                animateTo(baseScale, centeredX(baseScale), centeredY(baseScale));
            } else {
                float targetScale = baseScale * DOUBLE_TAP_ZOOM;
                float targetX = e.getX() - (e.getX() - transX) * (targetScale / scale);
                float targetY = e.getY() - (e.getY() - transY) * (targetScale / scale);
                targetX = clampPositionX(targetScale, targetX);
                targetY = clampPositionY(targetScale, targetY);
                animateTo(targetScale, targetX, targetY);
            }
            return true;
        }
    }
}
