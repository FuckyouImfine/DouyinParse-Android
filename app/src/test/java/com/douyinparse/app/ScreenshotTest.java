package com.douyinparse.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import com.douyinparse.app.core.Aweme;
import com.douyinparse.app.core.DouyinParser;
import com.douyinparse.app.history.HistoryRecord;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.ui.CookieTutorialActivity;
import com.douyinparse.app.ui.DownloadTaskAdapter;
import com.douyinparse.app.ui.LoginWebActivity;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.util.Prefs;
import com.douyinparse.app.util.QrCodec;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * 用 Robolectric 原生渲染把真实布局画成 PNG，用于在没有模拟器的机器上核对 UI。
 * 输出到 app/build/screenshots/，不属于交付物。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w430dp-h932dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ScreenshotTest {

    private static final File OUT = new File("build/screenshots");

    @Test
    public void captureAllScreens() throws Exception {
        OUT.mkdirs();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        idle();
        HistoryStore.clear(activity);

        EditText input = activity.findViewById(R.id.input_text);
        input.setText("7.43 复制打开抖音，看看【猫猫摄影师的作品】 https://v.douyin.com/iR2abcd/");

        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager().findFragmentByTag("parse");
        bind(fragment, DouyinParser.parse(new JSONObject(videoJson())));
        idle();
        tintCover(activity);
        shoot(activity, "ui-video.png");

        bind(fragment, DouyinParser.parse(new JSONObject(qualityHeavyJson())));
        idle();
        tintCover(activity);
        shoot(activity, "ui-video-quality.png");

        bind(fragment, DouyinParser.parse(new JSONObject(albumJson())));
        idle();
        shoot(activity, "ui-album.png");

        Method enter = ParseFragment.class.getDeclaredMethod("enterSelection", int.class);
        enter.setAccessible(true);
        enter.invoke(fragment, 1);
        idle();
        shoot(activity, "ui-album-select.png");
        activity.findViewById(R.id.album_cancel).performClick();
        idle();

        HistoryStore.clear(activity);
        seedHistory(activity);
        activity.findViewById(R.id.nav_history).performClick();
        idle();
        shoot(activity, "ui-history.png");

        Prefs.setCookie(activity, "sessionid=screenshot; ttwid=1%7Cdemo");
        Prefs.setProfile(activity, "猫の梦", "");
        activity.findViewById(R.id.nav_settings).performClick();
        idle();
        shoot(activity, "ui-settings.png");

        shootDownloadCards(activity);
        shootDownloadSheet(activity);
        shootLauncherIcon(activity);

        ActivityController<CookieTutorialActivity> tutorialController =
                Robolectric.buildActivity(CookieTutorialActivity.class).setup();
        shoot(tutorialController.get(), "ui-cookie-tutorial.png");
        tutorialController.close();

        ActivityController<LoginWebActivity> loginController =
                Robolectric.buildActivity(LoginWebActivity.class).setup();
        LoginWebActivity login = loginController.get();
        idle();
        shoot(login, "ui-login.png");

        ImageView qrImage = login.findViewById(R.id.qr_image);
        Bitmap qrBitmap = QrCodec.render("https://v.douyin.com/demo-qr/?hide_nav_bar=1", 640);
        qrImage.setImageBitmap(qrBitmap);
        qrImage.setVisibility(View.VISIBLE);
        login.findViewById(R.id.qr_loading).setVisibility(View.GONE);
        ((TextView) login.findViewById(R.id.qr_state)).setText(R.string.login_qr_ready);
        shoot(login, "ui-login-qr.png");

        StringBuilder longCookie = new StringBuilder("sessionid=screenshot-cookie; ttwid=1%7Cdemo; ");
        for (int i = 0; i < 40; i++) {
            longCookie.append("uid_tt_").append(i).append("=abcdefghijklmnopqrstuvwxyz; ");
        }
        Prefs.setCookie(login, longCookie.toString());
        login.showManualDialog();
        idle();
        if (login.getManualDialog() != null && login.getManualDialog().getWindow() != null) {
            shootView(login.getManualDialog().getWindow().getDecorView(),
                    "ui-login-cookie.png");
        }
    }

    private void shootDownloadCards(MainActivity activity) throws Exception {
        androidx.recyclerview.widget.RecyclerView list =
                new androidx.recyclerview.widget.RecyclerView(activity);
        list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(activity));
        list.setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 16));
        list.setBackgroundColor(activity.getColor(R.color.bg));
        DownloadTaskAdapter adapter = new DownloadTaskAdapter();
        list.setAdapter(adapter);

        DownloadCenter.TaskState downloading = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/a.mp4", "海边的日落",
                        "", "海边的日落也太治愈了，这个机位值得收藏",
                        DownloadCenter.Kind.VIDEO));
        downloading.status = DownloadCenter.ItemStatus.DOWNLOADING;
        downloading.percent = 42;
        downloading.bytes = 8_400_000;
        downloading.totalBytes = 20_000_000;
        downloading.speed = 2_400_000;

        DownloadCenter.TaskState waiting = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/b.jpg", "展览_02",
                        "", "九张图带你逛完整个展 · 2", DownloadCenter.Kind.IMAGE));

        DownloadCenter.TaskState done = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/c.mp4", "鼓浪屿",
                        "", "凌晨四点的鼓浪屿", DownloadCenter.Kind.VIDEO));
        done.status = DownloadCenter.ItemStatus.DONE;
        done.percent = 100;
        done.bytes = 12_000_000;
        done.totalBytes = 12_000_000;

        DownloadCenter.TaskState failed = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/d.jpg", "泉州_03",
                        "", "在泉州吃了三天", DownloadCenter.Kind.IMAGE));
        failed.status = DownloadCenter.ItemStatus.FAILED;
        failed.percent = 18;
        failed.bytes = 1_200_000;
        failed.totalBytes = 6_000_000;
        failed.message = "服务器返回 403";

        adapter.submit(java.util.Arrays.asList(downloading, waiting, done, failed));
        idle();
        shootView(list, "ui-download-cards.png");
    }

    private void shootDownloadSheet(MainActivity activity) throws Exception {
        View sheet = activity.getLayoutInflater()
                .inflate(R.layout.dialog_download_tasks, null, false);
        androidx.recyclerview.widget.RecyclerView list = sheet.findViewById(R.id.download_list);
        list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(activity));
        DownloadTaskAdapter adapter = new DownloadTaskAdapter();
        list.setAdapter(adapter);

        DownloadCenter.TaskState downloading = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/a.mp4", "海边的日落",
                        "", "海边的日落也太治愈了，这个机位值得收藏",
                        DownloadCenter.Kind.VIDEO));
        downloading.status = DownloadCenter.ItemStatus.DOWNLOADING;
        downloading.percent = 42;
        downloading.bytes = 8_400_000;
        downloading.totalBytes = 20_000_000;
        downloading.speed = 2_400_000;

        DownloadCenter.TaskState done = new DownloadCenter.TaskState(
                new DownloadCenter.Task("https://example.com/c.mp4", "鼓浪屿",
                        "", "凌晨四点的鼓浪屿", DownloadCenter.Kind.VIDEO));
        done.status = DownloadCenter.ItemStatus.DONE;
        done.percent = 100;
        done.bytes = 12_000_000;
        done.totalBytes = 12_000_000;

        adapter.submit(java.util.Arrays.asList(downloading, done));
        ((TextView) sheet.findViewById(R.id.download_summary)).setText("已完成 1/2");
        list.getLayoutParams().height = dp(activity, 256);
        idle();
        shootView(sheet, "ui-download-sheet.png");
    }

    private void shootLauncherIcon(MainActivity activity) throws Exception {
        Drawable icon = activity.getDrawable(R.mipmap.ic_launcher);
        int size = 432;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        if (icon != null) {
            icon.setBounds(0, 0, size, size);
            icon.draw(canvas);
        }
        File file = new File(OUT, "ui-launcher-icon.png");
        try (FileOutputStream out = new FileOutputStream(file)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private static int dp(android.content.Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static void seedHistory(MainActivity activity) {
        long now = System.currentTimeMillis();
        add(activity, "7300000000000000101", "海边的日落也太治愈了，这个机位值得收藏",
                "猫猫摄影师", "video", "1080P", 0, now - 20 * 60 * 1000);
        add(activity, "7300000000000000102", "九张图带你逛完整个展，最后一张最出片",
                "猫猫摄影师", "image", "", 6, now - 2 * 60 * 60 * 1000);
        add(activity, "7300000000000000103", "凌晨四点的鼓浪屿，只有海浪和路灯",
                "阿泽的旅行日记", "video", "720P", 0, now - 26 * 60 * 60 * 1000);
        add(activity, "7300000000000000104", "在泉州吃了三天，这几家真的可以反复去",
                "一只吃货猫", "image", "", 9, now - 3L * 24 * 60 * 60 * 1000);
        add(activity, "7300000000000000105", "把夏天装进相机里",
                "胶片日记", "video", "1080P", 0, now - 6L * 24 * 60 * 60 * 1000);
    }

    private static void add(MainActivity activity, String id, String title, String author,
                            String type, String quality, int count, long time) {
        HistoryRecord record = new HistoryRecord();
        record.awemeId = id;
        record.url = "https://www.douyin.com/video/" + id;
        record.title = title;
        record.author = author;
        record.type = type;
        record.quality = quality;
        record.imageCount = count;
        record.time = time;
        HistoryStore.add(activity, record);
    }

    private static void tintCover(MainActivity activity) {
        ImageView cover = activity.findViewById(R.id.cover);
        cover.setImageDrawable(new ColorDrawable(Color.parseColor("#2B2F36")));
    }

    private static void shoot(android.app.Activity activity, String name) throws Exception {
        View root = activity.getWindow().getDecorView();
        float density = activity.getResources().getDisplayMetrics().density;
        int width = (int) (430 * density);
        int height = (int) (932 * density);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        idle();
        drawToFile(root, width, height, name);
    }

    private static void shootView(View root, String name) throws Exception {
        float density = root.getResources().getDisplayMetrics().density;
        int width = (int) (430 * density);
        int maxHeight = (int) (932 * density);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        int height = Math.max(1, Math.min(maxHeight, root.getMeasuredHeight()));
        root.layout(0, 0, width, height);
        idle();
        drawToFile(root, width, height, name);
    }

    private static void drawToFile(View root, int width, int height, String name) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        root.draw(canvas);
        File file = new File(OUT, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private static void bind(ParseFragment fragment, Aweme aweme) throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod("bind", Aweme.class);
        method.setAccessible(true);
        method.invoke(fragment, aweme);
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static String qualityHeavyJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000009\","
                + "\"desc\":\"多清晰度测试\","
                + "\"create_time\":1700000000,"
                + "\"author\":{\"nickname\":\"猫猫摄影师\"},"
                + "\"statistics\":{\"digg_count\":128000,\"comment_count\":3500,\"share_count\":9200},"
                + "\"video\":{"
                + "  \"duration\":16000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"bit_rate\":2500000,\"quality_type\":{\"name\":\"1080p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080-low.mp4\"]}},"
                + "    {\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"bit_rate\":1500000,\"quality_type\":{\"name\":\"720p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}},"
                + "    {\"bit_rate\":900000,\"quality_type\":{\"name\":\"540p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/540.mp4\"]}},"
                + "    {\"bit_rate\":600000,\"quality_type\":{\"name\":\"480p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/480.mp4\"]}},"
                + "    {\"bit_rate\":400000,\"quality_type\":{\"name\":\"360p\"},\"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/360.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static String videoJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000001\","
                + "\"desc\":\"海边的日落也太治愈了，这个机位值得收藏\","
                + "\"create_time\":1700000000,"
                + "\"aweme_type\":0,"
                + "\"author\":{\"nickname\":\"猫猫摄影师\",\"sec_uid\":\"MS4wLjABAAAA\"},"
                + "\"statistics\":{\"digg_count\":128000,\"comment_count\":3500,\"share_count\":9200},"
                + "\"video\":{"
                + "  \"duration\":15000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"gear_name\":\"normal_1080_0\",\"bit_rate\":3000000,\"quality_type\":{\"name\":\"1080p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"gear_name\":\"normal_720_0\",\"bit_rate\":1500000,\"quality_type\":\"720p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static String albumJson() {
        return "{"
                + "\"aweme_id\":\"7300000000000000003\","
                + "\"aweme_type\":68,"
                + "\"desc\":\"九张图带你逛完整个展\","
                + "\"create_time\":1700000000,"
                + "\"author\":{\"nickname\":\"猫猫摄影师\"},"
                + "\"statistics\":{\"digg_count\":56000,\"comment_count\":1200,\"share_count\":3000},"
                + "\"images\":["
                + "  {\"url_list\":[\"https://p3.douyinpic.com/a.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/b.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/c.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/d.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/e.jpeg\"]},"
                + "  {\"url_list\":[\"https://p3.douyinpic.com/f.jpeg\"]}"
                + "]}}";
    }
}