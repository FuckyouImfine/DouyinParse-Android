package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;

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
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.lang.reflect.Method;

/**
 * 第二批解析首页回归：48dp 触控热区、悬浮导航安全区、IME/系统栏 Insets、
 * 长 URL/长文案边界与小屏可达性。仅验证当前实现，不改业务解析/下载逻辑。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w430dp-h932dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class Batch2LayoutGuardTest {

    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        activity = controller.get();
        idle();
        Prefs.setAutoClipboard(activity, false);
        HistoryStore.clear(activity);
        layoutToScreen();
    }

    @After
    public void tearDown() {
        Prefs.setAutoClipboard(activity, false);
        controller.close();
    }

    @Test
    public void parseTouchTargetsAndNavSafeArea() {
        EditText input = activity.findViewById(R.id.input_text);
        input.setText("https://www.xiaohongshu.com/explore/65f2a4b0000000001203f4a2");
        idle();
        layoutToScreen();

        assertTouchTarget(R.id.btn_header_settings, "头部设置");
        assertTouchTarget(R.id.btn_paste, "粘贴");
        assertTouchTarget(R.id.btn_parse, "解析按钮");
        assertTouchTarget(R.id.btn_clear, "清除输入");

        NestedScrollView scroll = activity.findViewById(R.id.scroll_content);
        assertTrue("滚动内容应裁剪到悬浮导航上方", scroll.getClipToPadding());
        assertEquals("底部留白应复用 floating_nav_space Token",
                activity.getResources().getDimensionPixelSize(R.dimen.floating_nav_space),
                scroll.getPaddingBottom());

        View nav = activity.findViewById(R.id.bottom_nav);
        int viewportBottom = bottomInWindow(scroll) - scroll.getPaddingBottom();
        int navTop = topInWindow(nav);
        assertTrue("内容视口底边应在悬浮导航上方，gap=" + (navTop - viewportBottom) + "px",
                navTop - viewportBottom >= dp(14));
    }

    @Test
    public void insetsReserveSystemBottomAndImeSpace() {
        NestedScrollView scroll = activity.findViewById(R.id.scroll_content);
        int base = activity.getResources().getDimensionPixelSize(R.dimen.floating_nav_space);
        int systemBottom = dp(24);
        WindowInsetsCompat bars = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(),
                        Insets.of(0, 0, 0, systemBottom))
                .build();
        ViewCompat.dispatchApplyWindowInsets(scroll, bars);
        idle();
        assertEquals("系统导航栏高度应追加到滚动底部留白",
                base + systemBottom, scroll.getPaddingBottom());

        EditText input = activity.findViewById(R.id.input_text);
        input.setText("https://v.douyin.com/iR2abcd/");
        input.requestFocus();
        idle();
        int imeBottom = dp(300);
        WindowInsetsCompat withIme = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(),
                        Insets.of(0, 0, 0, systemBottom))
                .setInsets(WindowInsetsCompat.Type.ime(),
                        Insets.of(0, 0, 0, imeBottom))
                .build();
        ViewCompat.dispatchApplyWindowInsets(scroll, withIme);
        idle();
        assertEquals("Android 8-14 由 adjustResize 缩小窗口，不应重复叠加 IME 留白",
                base + systemBottom, scroll.getPaddingBottom());
        int imeMargin = dp(12);
        assertEquals("Android 15+ edge-to-edge 需叠加 IME 高度",
                Math.max(base + systemBottom, imeBottom + imeMargin),
                ParseFragment.computeScrollBottomPadding(base, systemBottom,
                        imeBottom, imeMargin, true));
        assertEquals("Android 8-14 不应叠加 IME 高度",
                base + systemBottom,
                ParseFragment.computeScrollBottomPadding(base, systemBottom,
                        imeBottom, imeMargin, false));

        // 关闭键盘后回到只避让系统导航栏与悬浮导航的状态
        ViewCompat.dispatchApplyWindowInsets(scroll, bars);
        idle();
        assertEquals(base + systemBottom, scroll.getPaddingBottom());
    }

    @Test
    public void albumActionsStayAboveFloatingNavAndFooterReachable() throws Exception {
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        bindXhs(fragment, xhsAlbumResult());
        idle();
        layoutToScreen();

        NestedScrollView scroll = activity.findViewById(R.id.scroll_content);
        View btnDownload = activity.findViewById(R.id.btn_download);
        View footer = activity.findViewById(R.id.footer_result_note);
        assertNotNull(btnDownload);
        assertNotNull(footer);

        int visibleBottom = bottomInWindow(scroll) - scroll.getPaddingBottom();
        assertTrue("图集主操作按钮应在悬浮导航上方完整可见, bottom="
                        + bottomInWindow(btnDownload) + ", viewport=" + visibleBottom,
                bottomInWindow(btnDownload) <= visibleBottom);

        int maxScroll = Math.max(0, maxScrollY(scroll));
        scroll.scrollTo(0, maxScroll);
        idle();
        layoutToScreen();
        Rect footerRect = rectIn(scroll, footer);
        int visibleBottomWithScroll =
                scroll.getHeight() - scroll.getPaddingBottom() + scroll.getScrollY();
        assertTrue("滚动到底部后页脚说明应完整露出, rect=" + footerRect
                        + ", visibleBottom=" + visibleBottomWithScroll,
                footerRect.bottom <= visibleBottomWithScroll + dp(1));

        assertTouchTarget(R.id.btn_download, "保存图集");
        assertTouchTarget(R.id.btn_copy, "复制图集文案");
        invoke(fragment, "enterSelection", 1);
        idle();
        layoutToScreen();
        assertTouchTarget(R.id.album_cancel, "取消多选");
        assertTouchTarget(R.id.btn_download, "保存所选");
    }

    @Test
    public void longUrlAndLongCaptionStayBounded() throws Exception {
        EditText input = activity.findViewById(R.id.input_text);
        StringBuilder longUrl = new StringBuilder(
                "https://www.xiaohongshu.com/explore/65f2a4b0000000001203f4a2?");
        for (int i = 0; i < 14; i++) {
            longUrl.append("xhs_trace_param=").append(i).append("&");
        }
        input.setText(longUrl.toString());
        input.setSelection(input.getText().length());
        idle();
        layoutToScreen();
        assertEquals("URL 输入框应保持单行横向滚动", 1, input.getLineCount());
        assertTrue("输入框宽度不应溢出屏幕", rightInWindow(input) <= dp(430) - dp(28));

        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        bind(fragment, DouyinParser.parse(new JSONObject(longVideoJson())));
        idle();
        layoutToScreen();

        TextView author = activity.findViewById(R.id.author);
        TextView desc = activity.findViewById(R.id.desc);
        assertEquals("作者名应单行截断", 1, author.getMaxLines());
        assertEquals(TextUtils.TruncateAt.END, author.getEllipsize());
        assertTrue("超长文案应限制行数", desc.getMaxLines() > 0 && desc.getMaxLines() <= 3);
        assertEquals(TextUtils.TruncateAt.END, desc.getEllipsize());
        assertTrue("超长文案实际行数不应超过限制", desc.getLineCount() <= desc.getMaxLines());
        assertTrue("结果卡宽度不应溢出屏幕",
                activity.findViewById(R.id.result_card).getWidth() <= dp(430));

        NestedScrollView scroll = activity.findViewById(R.id.scroll_content);
        View btnDownload = activity.findViewById(R.id.btn_download);
        assertTouchTarget(R.id.btn_download, "下载视频");
        assertTouchTarget(R.id.btn_copy, "复制视频文案");
        assertTouchTarget(R.id.desc_copy_hint, "文案复制行");
        com.google.android.material.button.MaterialButtonToggleGroup group =
                activity.findViewById(R.id.quality_group);
        assertTrue("清晰度分段不应为空", group.getChildCount() > 0);
        for (int i = 0; i < group.getChildCount(); i++) {
            View chip = group.getChildAt(i);
            assertTrue("清晰度分段触控热区不足 48dp",
                    chip.getWidth() >= dp(48) - 1 && chip.getHeight() >= dp(48) - 1);
        }
        scroll.scrollTo(0, Math.max(0, maxScrollY(scroll)));
        idle();
        Rect rect = rectIn(scroll, btnDownload);
        int visibleBottom = scroll.getHeight() - scroll.getPaddingBottom() + scroll.getScrollY();
        assertTrue("长结果滚动后下载入口应可完整触达, rect=" + rect,
                rect.bottom <= visibleBottom + dp(1));
    }

    @Test
    public void errorStateActionsMeetTouchTargets() throws Exception {
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        invoke(fragment, "finishError", "网络异常：连接超时，请检查网络后重试。");
        idle();
        layoutToScreen();
        View retry = activity.findViewById(R.id.btn_retry);
        assertNotNull(retry);
        assertTouchTarget(R.id.btn_retry, "重试");
        View settings = activity.findViewById(R.id.btn_error_settings);
        if (settings != null && settings.getVisibility() == View.VISIBLE) {
            assertTouchTarget(R.id.btn_error_settings, "错误卡片设置入口");
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xxhdpi")
    public void compactScreenKeepsInputAndParseReachableWithIme() {
        layoutToScreen();
        EditText input = activity.findViewById(R.id.input_text);
        input.setText("https://v.douyin.com/iR2abcd/");
        input.requestFocus();
        idle();
        layoutToScreen();

        NestedScrollView scroll = activity.findViewById(R.id.scroll_content);
        assertTrue("小屏内容不应出现横向溢出",
                scroll.getChildAt(0).getWidth() <= scroll.getWidth());
        assertTouchTarget(R.id.btn_parse, "小屏解析按钮");

        // 模拟 Android 8-14 adjustResize：IME 出现后窗口高度缩短 280dp
        int fullHeight = activity.getResources().getDisplayMetrics().heightPixels;
        layoutToSize(activity.getResources().getDisplayMetrics().widthPixels,
                fullHeight - dp(280));
        View btnParse = activity.findViewById(R.id.btn_parse);
        int viewportBottom = scroll.getHeight() - scroll.getPaddingBottom();
        Rect rect = rectIn(scroll, btnParse);
        if (rect.bottom > viewportBottom) {
            scroll.scrollBy(0, rect.bottom - viewportBottom);
            idle();
        }
        rect = rectIn(scroll, btnParse);
        int visibleBottomAfterScroll =
                scroll.getHeight() - scroll.getPaddingBottom() + scroll.getScrollY();
        assertTrue("窗口缩短后解析按钮应可滚动到可见区域, rect=" + rect
                        + ", visibleBottom=" + visibleBottomAfterScroll,
                rect.bottom <= visibleBottomAfterScroll + dp(2));

        // 恢复全屏后检查页面底部说明仍能滚动到悬浮导航上方
        layoutToSize(activity.getResources().getDisplayMetrics().widthPixels, fullHeight);
        View localNote = activity.findViewById(R.id.footer_local_note);
        scroll.scrollTo(0, Math.max(0, maxScrollY(scroll)));
        idle();
        layoutToScreen();
        rect = rectIn(scroll, localNote);
        int visibleBottom = scroll.getHeight() - scroll.getPaddingBottom() + scroll.getScrollY();
        assertTrue("小屏底部说明应可滚动到悬浮导航上方, rect=" + rect
                        + ", visibleBottom=" + visibleBottom,
                rect.bottom <= visibleBottom + dp(1));
    }

    private void assertTouchTarget(int id, String label) {
        View v = activity.findViewById(id);
        assertNotNull(label + " 应存在", v);
        assertTrue(label + " 宽度不足 48dp: " + v.getWidth() / getDensity(),
                v.getWidth() >= dp(48) - 1);
        assertTrue(label + " 高度不足 48dp: " + v.getHeight() / getDensity(),
                v.getHeight() >= dp(48) - 1);
    }

    private float getDensity() {
        return activity.getResources().getDisplayMetrics().density;
    }

    private int dp(int value) {
        return Math.round(value * getDensity());
    }

    private void layoutToScreen() {
        layoutToSize(activity.getResources().getDisplayMetrics().widthPixels,
                activity.getResources().getDisplayMetrics().heightPixels);
    }

    private void layoutToSize(int width, int height) {
        View root = activity.getWindow().getDecorView();
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        idle();
    }

    private int maxScrollY(NestedScrollView scroll) {
        View content = scroll.getChildAt(0);
        if (content == null) {
            return 0;
        }
        int viewport = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        return content.getHeight() - viewport;
    }

    private static Rect rectIn(ViewGroup ancestor, View descendant) {
        Rect rect = new Rect(0, 0, descendant.getWidth(), descendant.getHeight());
        ancestor.offsetDescendantRectToMyCoords(descendant, rect);
        return rect;
    }

    private static int topInWindow(View v) {
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return loc[1];
    }

    private static int bottomInWindow(View v) {
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return loc[1] + v.getHeight();
    }

    private static int rightInWindow(View v) {
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return loc[0] + v.getWidth();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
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

    private static void bindXhs(ParseFragment fragment, UnifiedParseResult result)
            throws Exception {
        Method method = ParseFragment.class.getDeclaredMethod(
                "bindXhs", UnifiedParseResult.class);
        method.setAccessible(true);
        method.invoke(fragment, result);
    }

    private static String longVideoJson() {
        StringBuilder desc = new StringBuilder();
        for (int i = 0; i < 24; i++) {
            desc.append("超长标题回归文案第").append(i + 1)
                    .append("段，用来模拟实际分享文案很长且带多个话题标签的情况。 ");
        }
        desc.append("#超长文案 #解析结果 #布局回归 #自动化测试");
        return "{"
                + "\"aweme_id\":\"7300000000000000002\","
                + "\"desc\":\"" + desc + "\","
                + "\"create_time\":" + (System.currentTimeMillis() / 1000L - 3600) + ","
                + "\"aweme_type\":0,"
                + "\"author\":{\"nickname\":\"这是一个非常非常长的作者昵称用于验证单行截断不会挤压右侧平台徽标\","
                + "\"sec_uid\":\"MS4wLjABAAAA\"},"
                + "\"statistics\":{\"digg_count\":128000,\"comment_count\":2046,"
                + "\"share_count\":3851},"
                + "\"video\":{"
                + "  \"duration\":32000,"
                + "  \"cover\":{\"url_list\":[\"https://p3.douyinpic.com/cover.jpeg\"]},"
                + "  \"bit_rate\":["
                + "    {\"gear_name\":\"normal_1080_0\",\"bit_rate\":3000000,"
                + "     \"quality_type\":{\"name\":\"1080p\"},"
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/1080.mp4\"]}},"
                + "    {\"gear_name\":\"normal_720_0\",\"bit_rate\":1500000,"
                + "     \"quality_type\":\"720p\","
                + "     \"play_addr\":{\"url_list\":[\"https://v3.douyinvod.com/720.mp4\"]}}"
                + "  ]"
                + "}}";
    }

    private static UnifiedParseResult xhsAlbumResult() {
        XhsWorkData data = new XhsWorkData();
        data.workId = "65f2a4b0000000001203f4a2";
        data.sourceUrl = "https://www.xiaohongshu.com/explore/65f2a4b0000000001203f4a2";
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
        for (int i = 0; i < 6; i++) {
            String url = "https://sns-img-bd.xhscdn.com/note-0" + (i + 1) + ".jpg";
            UnifiedMediaItem item = new UnifiedMediaItem();
            item.url = url;
            item.originalUrl = url;
            item.thumbnailUrl = url;
            item.coverUrl = url;
            item.title = data.title;
            item.mediaType = "image";
            item.extension = DownloadNamingPolicy.resolveExtension(url, ".jpg");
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