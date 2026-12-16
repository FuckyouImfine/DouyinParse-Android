package com.douyinparse.app.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.douyinparse.app.R;
import com.douyinparse.app.util.DownloadCenter;

import java.lang.reflect.Field;
import java.util.ArrayDeque;

/**
 * 图集预览页专用的保存提交队列。
 *
 * <p>复用 ParseFragment 现有的 {@link ImagePreviewDialogFragment.SaveListener} 任务构建逻辑，
 * 因此 Live 图片与视频配对、文件命名和权限处理仍走原链路。当前专项约束不允许修改
 * ParseFragment，这里在调用现有保存监听器时临时屏蔽其视图绑定，使
 * downloadPreviewImage() 中的 DownloadCenter.start() 正常执行、但不会自动弹出下载任务弹层。
 * 同时因为 DownloadCenter 同一时刻只接收一批任务，连续保存多张图片时先在预览侧排队，
 * 上一批任务结束后再依次转交。</p>
 */
final class PreviewSaveCoordinator {

    static final int RESULT_SUBMITTED = 0;
    static final int RESULT_QUEUED = 1;
    static final int RESULT_DUPLICATE = 2;
    static final int RESULT_FAILED = 3;

    private static final String TAG = "PreviewSaveCoordinator";

    private static PreviewSaveCoordinator instance;

    private final Context appContext;
    private final DownloadCenter center;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<PendingSave> pending = new ArrayDeque<>();

    private boolean listening;
    private boolean draining;

    private final DownloadCenter.Listener centerListener = state -> {
        if (!state.running) {
            main.post(this::drain);
        }
    };

    static synchronized PreviewSaveCoordinator get(@NonNull Context context) {
        if (instance == null) {
            instance = new PreviewSaveCoordinator(context.getApplicationContext());
        }
        return instance;
    }

    private PreviewSaveCoordinator(@NonNull Context appContext) {
        this.appContext = appContext;
        this.center = DownloadCenter.get(appContext);
    }

    int enqueue(@Nullable ImagePreviewDialogFragment.SaveListener listener,
                @Nullable Fragment parent, String url, int index) {
        if (listener == null || url == null || url.trim().isEmpty()) {
            return RESULT_FAILED;
        }
        String key = saveKey(url, index);
        for (PendingSave item : pending) {
            if (key.equals(item.key)) {
                return RESULT_DUPLICATE;
            }
        }

        if (!center.isRunning() && pending.isEmpty()) {
            return submit(listener, parent, url, index) ? RESULT_SUBMITTED : RESULT_FAILED;
        }

        pending.addLast(new PendingSave(listener, parent, url, index, key));
        syncCenterListener();
        if (!center.isRunning()) {
            main.post(this::drain);
        }
        return RESULT_QUEUED;
    }

    private void drain() {
        if (draining) {
            return;
        }
        if (center.isRunning()) {
            syncCenterListener();
            return;
        }
        draining = true;
        try {
            while (!pending.isEmpty() && !center.isRunning()) {
                PendingSave next = pending.pollFirst();
                if (next == null) {
                    break;
                }
                if (!submit(next.listener, next.parent, next.url, next.index)) {
                    toast(R.string.preview_save_failed);
                }
            }
        } finally {
            draining = false;
        }
        syncCenterListener();
    }

    private boolean submit(@NonNull ImagePreviewDialogFragment.SaveListener listener,
                           @Nullable Fragment parent, String url, int index) {
        if (parent != null && !parent.isAdded()) {
            return false;
        }

        Field bindingField = null;
        Object bindingBackup = null;
        if (parent != null) {
            try {
                bindingField = resolveBindingField(parent.getClass());
                if (bindingField != null) {
                    bindingBackup = bindingField.get(parent);
                    if (bindingBackup != null) {
                        bindingField.set(parent, null);
                    } else {
                        bindingField = null;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "unable to suppress download sheet before submit", t);
                bindingField = null;
            }
        }

        try {
            int beforeCount = center.snapshot().tasks.size();
            listener.onSavePreviewImage(url, index);
            DownloadCenter.State after = center.snapshot();
            return after.running || after.tasks.size() > beforeCount;
        } catch (Throwable t) {
            Log.w(TAG, "preview save submit failed", t);
            return false;
        } finally {
            if (bindingField != null) {
                try {
                    bindingField.set(parent, bindingBackup);
                } catch (Throwable t) {
                    Log.w(TAG, "unable to restore parent binding", t);
                }
            }
        }
    }

    @Nullable
    private static Field resolveBindingField(@NonNull Class<?> type) {
        try {
            Field field = type.getDeclaredField("b");
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    private void syncCenterListener() {
        boolean need = !pending.isEmpty();
        if (need && !listening) {
            center.addListener(centerListener);
            listening = true;
        } else if (!need && listening) {
            center.removeListener(centerListener);
            listening = false;
        }
    }

    private static String saveKey(String url, int index) {
        return index + "|" + url;
    }

    private void toast(int stringRes) {
        Toast.makeText(appContext, stringRes, Toast.LENGTH_SHORT).show();
    }

    private static final class PendingSave {
        final ImagePreviewDialogFragment.SaveListener listener;
        final Fragment parent;
        final String url;
        final int index;
        final String key;

        PendingSave(ImagePreviewDialogFragment.SaveListener listener, Fragment parent,
                    String url, int index, String key) {
            this.listener = listener;
            this.parent = parent;
            this.url = url;
            this.index = index;
            this.key = key;
        }
    }
}