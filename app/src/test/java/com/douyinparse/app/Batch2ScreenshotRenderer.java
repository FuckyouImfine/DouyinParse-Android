package com.douyinparse.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;

import androidx.recyclerview.widget.RecyclerView;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinParser;
import com.douyinparse.app.core.model.UnifiedMediaItem;
import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.download.DownloadNamingPolicy;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.util.Prefs;
import com.douyinparse.app.xhs.model.XhsWorkData;

import org.json.JSONObject;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * UI v1.0 第二批：解析首页主要状态实际实现截图。
 * 使用 Robolectric NATIVE 渲染真实 layout；封面/图集缩略图为测试用纯色替身（离线环境不加载网络图）。
 */
final class Batch2ScreenshotRenderer {

    private static final File OUT = new File("build/screenshots");
    private static final String DOUYIN_SHARE =
            "7.68 复制打开抖音，看看【阿梨的慢生活】 https://v.douyin.com/iR2abcd/";
    private static final String NEW_DOUYIN_SHARE =
            "8.12 复制打开抖音，看看【阿梨的慢生活】 https://v.douyin.com/iR9xyz/";
    private static final String XHS_URL =
            "https://www.xiaohongshu.com/explore/65f2a4b0000000001203f4a2";

    private Batch2ScreenshotRenderer() {
    }

    static void renderAll(String prefix) throws Exception {
        OUT.mkdirs();

        shootState(prefix, "empty", (activity, fragment, controller) -> {
        });

        shootState(prefix, "input-xhs", (activity, fragment, controller) -> {
            EditText input = activity.findViewById(R.id.input_text);
            input.setText(XHS_URL);
            input.setSelection(0);
        });

        shootState(prefix, "clipboard", (activity, fragment, controller) -> {
            EditText input = activity.findViewById(R.id.input_text);
            input.setText(DOUYIN_SHARE);
            input.setSelection(0);
            Prefs.setAutoClipboard(activity, true);
            ClipboardManager manager = (ClipboardManager) activity.getSystemService(
                    Context.CLIPBOARD_SERVICE);
            manager.setPrimaryClip(ClipData.newPlainText("share", NEW_DOUYIN_SHARE));
            fragment.detectClipboard();
        });

        shootState(prefix, "parsing", (activity, fragment, controller) -> {
            EditText input = activity.findViewById(R.id.input_text);
            input.setText(DOUYIN_SHARE);
            input.setSelection(0);
            invoke(fragment, "showLoading", "正在识别链接…");
        });

        shootState(prefix, "error", (activity, fragment, controller) -> {
            EditText input = activity.findViewById(R.id.input_text);
            input.setText(XHS_URL);
            input.setSelection(0);
            invoke(fragment, "finishError", "网络异常：连接超时，请检查网络后重试。");
        });

        shootState(prefix, "video", (activity, fragment, controller) -> {
            bind(fragment, DouyinParser.parse(new JSONObject(videoJson())));
            ImageView cover = activity.findViewById(R.id.cover);
            float density = activity.getResources().getDisplayMetrics().density;
            cover.setImageDrawable(rounded(Color.parseColor("#5E5A86"), 16 * density));
        });

        shootState(prefix, "album", (activity, fragment, controller) -> {
            bindXhs(fragment, xhsAlbumResult());
            paintAlbum(activity);
        });

        shootState(prefix, "album-select", (activity, fragment, controller) -> {
            bindXhs(fragment, xhsAlbumResult());
            invoke(fragment, "enterSelection", 1);
            invoke(fragment, "toggleSelection", 3);
            paintAlbum(activity);
        });
    }

    private interface StateSetup {
        void apply(MainActivity activity, ParseFragment fragment,
                   ActivityController<MainActivity> controller) throws Exception;
    }

    private static void shootState(String prefix, String state, StateSetup setup) throws Exception {
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        idle();
        Prefs.setAutoClipboard(activity, false);
        HistoryStore.clear(activity);
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        setup.apply(activity, fragment, controller);
        idle();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350));
        shoot(activity, prefix + "-" + state + ".png");
        Prefs.setAutoClipboard(activity, false);
        controller.close();
    }

    private static void paintAlbum(MainActivity activity) {
        layoutRoot(activity);
        RecyclerView grid = activity.findViewById(R.id.album_grid);
        if (grid == null) {
            return;
        }
        int[] palette = {
                0xFFC9D6EA, 0xFFD8D2EA, 0xFFF1D9C9,
                0xFFC9E1D4, 0xFFF3D6DF, 0xFFD9E0F2
        };
        float density = activity.getResources().getDisplayMetrics().density;
        for (int i = 0; i < grid.getChildCount(); i++) {
            View child = grid.getChildAt(i);
            ImageView thumb = child.findViewById(R.id.album_thumb);
            if (thumb != null) {
                thumb.setImageDrawable(rounded(palette[i % palette.length], 14 * density));
            }
        }
        idle();
    }

    /** 截图中替代 Glide 圆角裁切结果：纯色圆角 Drawable，尺寸与代码中的 RoundedCorners 一致。 */
    private static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    private static void layoutRoot(MainActivity activity) {
        View root = activity.getWindow().getDecorView();
        float density = activity.getResources().getDisplayMetrics().density;
        int width = (int) (430 * density);
        int height = (int) (932 * density);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        idle();
    }

    private static void shoot(MainActivity activity, String name) throws Exception {
        layoutRoot(activity);
        View root = activity.getWindow().getDecorView();
        float density = activity.getResources().getDisplayMetrics().density;
        int width = (int) (430 * density);
        int height = (int) (932 * density);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        File file = new File(OUT, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private static void invoke(Object target, String name, Object... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] instanceof Integer ? int.class : args[i].getClass();
        }
        Method method = ParseFragment.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(target, args);
    }

    private static void bind(ParseFragment fragment, Aweme aweme) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod("bind", Aweme.class);
        method.setAccessible(true);
        method.invoke(fragment, aweme);
    }

    private static void bindXhs(ParseFragment fragment, UnifiedParseResult result) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod(
                "bindXhs", UnifiedParseResult.class);
        method.setAccessible(true);
        method.invoke(fragment, result);
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static String videoJson() {
        long yesterday = System.currentTimeMillis() / 1000L - 86400;
        return "{"
                + "\"aweme_id\":\"7300000000000000001\","
                + "\"desc\":\"把傍晚的风和橘色晚霞一起装进相册里。今天的城市散步路线，很适合下班后慢慢走。 #城市散步 #治愈系风景\","
                + "\"create_time\":" + yesterday + ","
                + "\"aweme_type\":0,"
                + "\"author\":{\"nickname\":\"阿梨的慢生活\",\"sec_uid\":\"MS4wLjABAAAA\"},"
                + "\"statistics\":{\"digg_count\":128000,\"comment_count\":2046,\"share_count\":3851},"
                + "\"video\":{"
                + "  \"duration\":32000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"gear_name\":\"normal_1080_0\",\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"gear_name\":\"normal_720_0\",\"bit_rate\":1500000,\"quality_type\":\"720p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}},"
                + "    {\"gear_name\":\"normal_540_0\",\"bit_rate\":800000,\"quality_type\":\"540p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/540.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static UnifiedParseResult xhsAlbumResult() {
        XhsWorkData data = new XhsWorkData();
        data.workId = "65f2a4b0000000001203f4a2";
        data.sourceUrl = XHS_URL;
        data.title = "周末在家做一杯燕麦拿铁，慢慢把下午过完。";
        data.description = "";
        data.authorId = "u1";
        data.authorName = "小猫与手冲咖啡";
        data.authorAvatar = "";
        data.coverUrl = "https://sns-img-bd.xhscdn.com/note-01.jpg";
        data.mediaType = "image";
        data.likedCount = 34000;
        data.collectedCount = 8621;
        data.commentCount = 512;
        data.tags.add("咖啡日常");
        data.tags.add("居家治愈");
        data.tags.add("周末计划");
        String[] urls = {
                "https://sns-img-bd.xhscdn.com/note-01.jpg",
                "https://sns-img-bd.xhscdn.com/note-02.jpg",
                "https://sns-img-bd.xhscdn.com/note-03.jpg",
                "https://sns-img-bd.xhscdn.com/note-04.jpg",
                "https://sns-img-bd.xhscdn.com/note-05.jpg",
                "https://sns-img-bd.xhscdn.com/note-06.jpg"
        };
        for (int i = 0; i < urls.length; i++) {
            UnifiedMediaItem item = new UnifiedMediaItem();
            item.url = urls[i];
            item.originalUrl = urls[i];
            item.thumbnailUrl = urls[i];
            item.coverUrl = urls[i];
            item.title = data.title;
            item.mediaType = "image";
            item.extension = DownloadNamingPolicy.resolveExtension(urls[i], ".jpg");
            item.mimeType = DownloadNamingPolicy.mimeForExtension(item.extension);
            item.index = i;
            if (i == 1) {
                item.liveVideoUrl = "https://sns-video-bd.xhscdn.com/live-02.mp4";
            }
            data.mediaResources.add(item);
        }
        data.detailJson = "{\"noteId\":\"65f2a4b0000000001203f4a2\"}";
        return UnifiedParseResult.fromXhs(data.sourceUrl, data.sourceUrl, data);
    }
}