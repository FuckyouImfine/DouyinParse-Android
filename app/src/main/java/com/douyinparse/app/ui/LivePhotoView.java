package com.douyinparse.app.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.douyinparse.app.BuildConfig;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** 已 prepare 完成的实况播放器缓存：重新打开或切回同一张 Live 图时直接复用，避免重新联网缓冲。 */
    private static final int MAX_CACHED_PLAYERS = 3;
    private static final String LOG_TAG = "LivePhotoView";
    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, MediaPlayer> PREPARED_CACHE =
            new LinkedHashMap<>(4, 0.75f, true);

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

    @VisibleForTesting
    public static void clearPreparedCache() {
        List<MediaPlayer> toRelease;
        synchronized (CACHE_LOCK) {
            toRelease = new ArrayList<>(PREPARED_CACHE.values());
            PREPARED_CACHE.clear();
        }
        for (MediaPlayer mp : toRelease) {
            safeRelease(mp);
        }
    }

    @VisibleForTesting
    static int cachedPlayerCountForTest() {
        synchronized (CACHE_LOCK) {
            return PREPARED_CACHE.size();
        }
    }

    @VisibleForTesting
    static MediaPlayer takeCachedPlayer(String url) {
        if (url == null) {
            return null;
        }
        synchronized (CACHE_LOCK) {
            return PREPARED_CACHE.remove(url);
        }
    }

    @VisibleForTesting
    static void putCachedPlayer(String url, MediaPlayer player) {
        if (url == null || url.trim().isEmpty() || player == null) {
            safeRelease(player);
            return;
        }
        List<MediaPlayer> toRelease = new ArrayList<>();
        synchronized (CACHE_LOCK) {
            MediaPlayer replaced = PREPARED_CACHE.remove(url);
            if (replaced != null && replaced != player) {
                toRelease.add(replaced);
            }
            PREPARED_CACHE.put(url, player);
            Iterator<Map.Entry<String, MediaPlayer>> iterator =
                    PREPARED_CACHE.entrySet().iterator();
            while (PREPARED_CACHE.size() > MAX_CACHED_PLAYERS && iterator.hasNext()) {
                MediaPlayer evicted = iterator.next().getValue();
                iterator.remove();
                if (evicted != player) {
                    toRelease.add(evicted);
                }
            }
        }
        for (MediaPlayer mp : toRelease) {
            safeRelease(mp);
        }
    }

    private static void logDebug(String message) {
        if (BuildConfig.DEBUG) {
            Log.d(LOG_TAG, message);
        }
    }

    private static void clearPlayerCallbacks(@Nullable MediaPlayer mp) {
        if (mp == null) {
            return;
        }
        try {
            mp.setOnPreparedListener(null);
            mp.setOnInfoListener(null);
            mp.setOnErrorListener(null);
        } catch (Exception ignored) {
        }
    }

    private static void safeRelease(@Nullable MediaPlayer mp) {
        if (mp == null) {
            return;
        }
        clearPlayerCallbacks(mp);
        try {
            if (mp.isPlaying()) {
                mp.pause();
            }
        } catch (Exception ignored) {
        }
        try {
            mp.setSurface(null);
        } catch (Exception ignored) {
        }
        try {
            mp.reset();
        } catch (Exception ignored) {
        }
        try {
            mp.release();
        } catch (Exception ignored) {
        }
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
        detachPlayerToCacheOrRelease();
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
        detachPlayerToCacheOrRelease();
        activeUrl = null;
        pendingUrl = null;
        prepared = false;
        wantPlaying = false;
        setAlpha(0f);
        setTranslationY(0f);
        setScaleX(1f);
        setScaleY(1f);
        setVisibility(View.GONE);
        setState(STATE_IDLE);
    }

    /** 彻底释放资源，页面销毁或 ViewHolder 回收时调用；已 prepare 的播放器会保留在缓存中复用。 */
    public void release() {
        detachPlayerToCacheOrRelease();
        activeUrl = null;
        pendingUrl = null;
        prepared = false;
        wantPlaying = false;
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
        if (surface == null || activeUrl == null || player != null || !surface.isValid()) {
            return;
        }
        MediaPlayer cached = takeCachedPlayer(activeUrl);
        if (cached != null) {
            logDebug("cache hit, reuse prepared player");
            player = cached;
            prepared = true;
            try {
                bindPlayerCallbacks(true);
                player.setLooping(true);
                player.setVolume(0f, 0f);
                player.setSurface(surface);
                updateTransform();
                if (wantPlaying) {
                    player.start();
                    revealVideo();
                } else {
                    setState(STATE_PAUSED);
                }
                return;
            } catch (Exception e) {
                releasePlayer();
            }
        }
        logDebug("cache miss, prepare from network");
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
            bindPlayerCallbacks(false);
            mp.setDataSource(activeUrl);
            mp.prepareAsync();
        } catch (Exception e) {
            releasePlayer();
            setState(STATE_ERROR);
        }
    }

    private void bindPlayerCallbacks(boolean alreadyPrepared) {
        MediaPlayer mp = player;
        if (mp == null) {
            return;
        }
        if (alreadyPrepared) {
            mp.setOnPreparedListener(null);
        } else {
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
                    releasePlayer();
                    setState(STATE_ERROR);
                }
            });
        }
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
                setState(STATE_ERROR);
            }
            return true;
        });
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
        MediaPlayer mp = player;
        player = null;
        prepared = false;
        safeRelease(mp);
    }

    /** 将已 prepare 的当前播放器暂停并暂存到 LRU 缓存，供重新打开或切回该图时直接复用。 */
    private void detachPlayerToCacheOrRelease() {
        MediaPlayer mp = player;
        player = null;
        boolean cacheable = prepared;
        prepared = false;
        if (mp == null) {
            return;
        }
        clearPlayerCallbacks(mp);
        String url = activeUrl;
        if (!cacheable || url == null || url.trim().isEmpty()) {
            safeRelease(mp);
            return;
        }
        try {
            if (mp.isPlaying()) {
                mp.pause();
            }
        } catch (Exception ignored) {
        }
        try {
            mp.seekTo(0);
        } catch (Exception ignored) {
        }
        try {
            mp.setSurface(null);
        } catch (Exception ignored) {
        }
        logDebug("detach prepared player to cache");
        putCachedPlayer(url, mp);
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
        detachPlayerToCacheOrRelease();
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
        detachPlayerToCacheOrRelease();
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