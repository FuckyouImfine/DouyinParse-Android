package com.douyinparse.app.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.AttributeSet;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 图集预览中的实况播放控件：静音循环播放、Fit Center 居中、支持暂停/继续与失败回调。
 * 不拦截触摸事件，手势仍由下层的 ZoomImageView 处理。
 */
public class LivePhotoView extends TextureView implements TextureView.SurfaceTextureListener {

    public static final int STATE_IDLE = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_PLAYING = 2;
    public static final int STATE_PAUSED = 3;
    public static final int STATE_ERROR = 4;

    public interface Listener {
        void onStateChanged(int state);
    }

    @Nullable
    private MediaPlayer player;
    @Nullable
    private Surface surface;
    @Nullable
    private String activeUrl;
    @Nullable
    private String pendingUrl;
    @Nullable
    private Listener listener;

    private boolean prepared;
    private boolean wantPlaying;
    private boolean layerVisible = true;
    private int playbackState = STATE_IDLE;

    public LivePhotoView(@NonNull Context context) {
        this(context, null);
    }

    public LivePhotoView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOpaque(false);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setSurfaceTextureListener(this);
    }

    public void setStateListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** 开始或继续播放指定实况视频。相同地址且已准备时会从当前进度继续。 */
    public void play(@Nullable String url) {
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        pendingUrl = url;
        layerVisible = true;
        if (url.equals(activeUrl)) {
            wantPlaying = true;
            setVisibility(View.VISIBLE);
            setAlpha(layerVisible ? 1f : 0f);
            if (player != null && prepared) {
                try {
                    if (!player.isPlaying()) {
                        player.start();
                    }
                    revealVideo();
                } catch (IllegalStateException e) {
                    setState(STATE_ERROR);
                }
                return;
            }
            if (player == null) {
                setState(STATE_LOADING);
                ensurePlayer();
            } else {
                setState(STATE_LOADING);
            }
            return;
        }

        activeUrl = url;
        releasePlayer();
        prepared = false;
        wantPlaying = true;
        setVisibility(View.VISIBLE);
        setAlpha(1f);
        setTranslationY(0f);
        setScaleX(1f);
        setScaleY(1f);
        setState(STATE_LOADING);
        ensurePlayer();
    }

    public void pause() {
        wantPlaying = false;
        if (player != null && prepared && player.isPlaying()) {
            try {
                player.pause();
            } catch (IllegalStateException ignored) {
            }
        }
        if (activeUrl != null) {
            setState(STATE_PAUSED);
        }
    }

    public void resume() {
        if (activeUrl == null && pendingUrl == null) {
            return;
        }
        wantPlaying = true;
        if (player == null) {
            if (pendingUrl != null) {
                setVisibility(View.VISIBLE);
                setState(STATE_LOADING);
                ensurePlayer();
            }
            return;
        }
        if (prepared) {
            try {
                if (!player.isPlaying()) {
                    player.start();
                }
                revealVideo();
            } catch (IllegalStateException e) {
                setState(STATE_ERROR);
            }
        } else {
            setState(STATE_LOADING);
        }
    }

    /** 停止播放并隐藏视频层；再次 play 会重新加载。 */
    public void stop() {
        activeUrl = null;
        pendingUrl = null;
        prepared = false;
        wantPlaying = false;
        releasePlayer();
        setAlpha(0f);
        setTranslationY(0f);
        setScaleX(1f);
        setScaleY(1f);
        setVisibility(View.GONE);
        setState(STATE_IDLE);
    }

    /** 彻底释放资源，页面销毁或 ViewHolder 回收时调用。 */
    public void release() {
        activeUrl = null;
        pendingUrl = null;
        prepared = false;
        wantPlaying = false;
        releasePlayer();
        if (surface != null) {
            surface.release();
            surface = null;
        }
        setVisibility(View.GONE);
        setState(STATE_IDLE);
    }

    /** 缩放态隐藏视频层（保留 Surface 与播放进度）。 */
    public void setLayerVisible(boolean visible) {
        layerVisible = visible;
        if (!visible) {
            setAlpha(0f);
        } else if (player != null && prepared && playbackState == STATE_PLAYING) {
            setAlpha(1f);
        }
    }

    public int getPlaybackState() {
        return playbackState;
    }

    @Nullable
    public String getActiveUrl() {
        return activeUrl;
    }

    private void ensurePlayer() {
        if (surface == null || activeUrl == null || player != null) {
            return;
        }
        if (!surface.isValid()) {
            return;
        }
        MediaPlayer mp = new MediaPlayer();
        player = mp;
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setVolume(0f, 0f);
            mp.setLooping(true);
            mp.setSurface(surface);
            mp.setOnPreparedListener(mediaPlayer -> {
                if (mediaPlayer != player) {
                    return;
                }
                prepared = true;
                updateTransform();
                try {
                    if (wantPlaying) {
                        mediaPlayer.start();
                        postDelayed(() -> {
                            if (player == mediaPlayer && prepared && wantPlaying) {
                                revealVideo();
                            }
                        }, 260);
                    } else {
                        setState(STATE_PAUSED);
                    }
                } catch (IllegalStateException e) {
                    setState(STATE_ERROR);
                }
            });
            mp.setOnInfoListener((mediaPlayer, what, extra) -> {
                if (mediaPlayer == player
                        && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    revealVideo();
                }
                return false;
            });
            mp.setOnErrorListener((mediaPlayer, what, extra) -> {
                if (mediaPlayer == player) {
                    releasePlayer();
                    prepared = false;
                    setState(STATE_ERROR);
                }
                return true;
            });
            mp.setDataSource(activeUrl);
            mp.prepareAsync();
        } catch (Exception e) {
            releasePlayer();
            prepared = false;
            setState(STATE_ERROR);
        }
    }

    private void revealVideo() {
        if (player == null || !prepared) {
            return;
        }
        setAlpha(layerVisible ? 1f : 0f);
        if (wantPlaying) {
            setState(STATE_PLAYING);
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.setOnPreparedListener(null);
                player.setOnInfoListener(null);
                player.setOnErrorListener(null);
                player.reset();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private void setState(int state) {
        playbackState = state;
        if (listener != null) {
            listener.onStateChanged(state);
        }
    }

    private void updateTransform() {
        if (player == null) {
            return;
        }
        int videoWidth = player.getVideoWidth();
        int videoHeight = player.getVideoHeight();
        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        float viewRatio = (float) viewWidth / viewHeight;
        float videoRatio = (float) videoWidth / videoHeight;
        Matrix matrix = new Matrix();
        float pivotX = viewWidth / 2f;
        float pivotY = viewHeight / 2f;
        if (videoRatio > viewRatio) {
            float scaleY = viewRatio / videoRatio;
            matrix.setScale(1f, scaleY, pivotX, pivotY);
        } else if (videoRatio < viewRatio) {
            float scaleX = videoRatio / viewRatio;
            matrix.setScale(scaleX, 1f, pivotX, pivotY);
        }
        setTransform(matrix);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateTransform();
    }

    @Override
    protected void onDetachedFromWindow() {
        releasePlayer();
        super.onDetachedFromWindow();
    }

    @Override
    public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surfaceTexture, int width, int height) {
        if (surface != null) {
            surface.release();
        }
        surface = new Surface(surfaceTexture);
        if (activeUrl == null && pendingUrl != null) {
            activeUrl = pendingUrl;
        }
        if (activeUrl != null) {
            if (player == null) {
                setState(STATE_LOADING);
            }
            ensurePlayer();
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surfaceTexture, int width, int height) {
        updateTransform();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surfaceTexture) {
        releasePlayer();
        prepared = false;
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (activeUrl != null) {
            setState(STATE_LOADING);
        } else {
            setState(STATE_IDLE);
        }
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surfaceTexture) {
    }
}