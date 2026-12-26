package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.cache.ParseCacheFixtures;
import com.douyinparse.app.cache.ParseCachePolicy;
import com.douyinparse.app.cache.ParseCacheStore;
import com.douyinparse.app.cache.ParseOutcome;
import com.douyinparse.app.cache.ParseRepository;
import com.douyinparse.app.cache.ParserEngine;
import com.douyinparse.app.cache.model.ParseCacheEntry;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.history.HistoryStore;
import com.douyinparse.app.ui.ParseFragment;
import com.douyinparse.app.util.DownloadCenter;
import com.douyinparse.app.util.Prefs;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ParseCacheUiTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        App.cacheRepository().clearAllCache();
        HistoryStore.clear(context);
        Prefs.setCookie(context, "");
        new XhsCookieProvider().clearCookie(context);
    }

    @Test
    public void submitCacheHitShowsLocalNoticeWithoutCookieOrPlatformParse() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7510000000000000001", System.currentTimeMillis());
        seed(entry);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        Prefs.setCookie(activity, "");
        ShadowDialog.reset();

        ParseFragment parse = parseFragment(activity);
        parse.fillLink(entry.normalizedUrl);
        activity.findViewById(R.id.btn_parse).performClick();
        idle();

        assertEquals(View.VISIBLE,
                activity.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.error_card).getVisibility());
        assertEquals("抖音作者", ((TextView) activity.findViewById(R.id.author)).getText().toString());
        TextView notice = activity.findViewById(R.id.cache_notice_text);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cache_notice).getVisibility());
        assertTrue(notice.getText().toString().contains("已使用本地解析结果"));
        assertEquals("缓存命中不得走 Cookie 登录门禁", 0,
                ShadowDialog.getShownDialogs().size());
        assertEquals("缓存命中不得清空为其他链接", "",
                ((EditText) activity.findViewById(R.id.input_text)).getText().toString());
        assertEquals("展示缓存不得重新写缓存", entry.fetchedAt,
                load(entry.cacheKey).fetchedAt);
    }

    @Test
    public void historyClickReadsCacheWithoutParseAndMissDoesNotAutoParse() {
        ParseCacheEntry entry = ParseCacheFixtures.xhsEntry(
                "65a100000000000000000011", System.currentTimeMillis());
        seed(entry);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();

        activity.openHistoryLink(entry.normalizedUrl);
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.error_card).getVisibility());
        assertTrue(((TextView) activity.findViewById(R.id.cache_notice_text))
                .getText().toString().contains("已使用本地解析结果"));

        MainActivity fresh = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ShadowDialog.reset();
        fresh.openHistoryLink("https://www.douyin.com/video/7999000000000000001");
        idle();
        assertEquals("历史未命中时不得自动解析", View.GONE,
                fresh.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, fresh.findViewById(R.id.error_card).getVisibility());
        assertEquals(View.GONE, fresh.findViewById(R.id.status_card).getVisibility());
        assertEquals(0, ShadowDialog.getShownDialogs().size());
        assertTrue(((EditText) fresh.findViewById(R.id.input_text)).getText().toString()
                .contains("7999000000000000001"));
    }

    @Test
    public void activityRecreateAndTabSwitchDoNotReparse() {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7510000000000000002", System.currentTimeMillis());
        seed(entry);
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        idle();
        parseFragment(activity).fillLink(entry.normalizedUrl);
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());

        activity.findViewById(R.id.nav_history).performClick();
        idle();
        activity.findViewById(R.id.nav_parse).performClick();
        idle();
        assertEquals("切换 Tab 不得丢失结果或重新解析", View.VISIBLE,
                activity.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.error_card).getVisibility());

        controller.recreate();
        idle();
        MainActivity recreated = controller.get();
        idle();
        assertEquals("Activity 重建后应恢复缓存结果且不重复解析", View.VISIBLE,
                recreated.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, recreated.findViewById(R.id.error_card).getVisibility());
        assertEquals(View.GONE, recreated.findViewById(R.id.status_card).getVisibility());
        assertTrue(((TextView) recreated.findViewById(R.id.cache_notice_text))
                .getText().toString().contains("已使用本地解析结果"));
        assertEquals("重建恢复不得刷新缓存时间", entry.fetchedAt,
                load(entry.cacheKey).fetchedAt);
    }

    @Test
    public void staleCacheAndExpiredMediaShowWarningsWithoutAutoRefresh() {
        long now = System.currentTimeMillis();
        ParseCacheEntry entry = ParseCacheFixtures.douyinLiveAlbumEntry(
                "7510000000000000003",
                now - ParseCachePolicy.CACHE_TTL_MS - 60000L, now - 1000L);
        seed(entry);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ShadowDialog.reset();
        parseFragment(activity).fillLink(entry.normalizedUrl);
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        idle();

        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.status_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.error_card).getVisibility());
        assertEquals(0, ShadowDialog.getShownDialogs().size());
        String notice = ((TextView) activity.findViewById(R.id.cache_notice_text))
                .getText().toString();
        assertTrue(notice.contains("缓存已过期"));
        assertTrue(notice.contains("媒体链接可能已过期"));
        assertEquals("过期只提示不得自动重新解析", entry.fetchedAt,
                load(entry.cacheKey).fetchedAt);
    }

    @Test
    public void refreshFailureKeepsOldCacheAndResultVisible() throws Exception {
        ParseCacheEntry entry = ParseCacheFixtures.xhsEntry(
                "65a100000000000000000012", System.currentTimeMillis());
        seed(entry);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        new XhsCookieProvider().clearCookie(activity);
        parseFragment(activity).fillLink(entry.normalizedUrl);
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());

        activity.findViewById(R.id.btn_cache_refresh).performClick();
        TextView notice = activity.findViewById(R.id.cache_notice_text);
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline
                && !notice.getText().toString().contains("刷新失败")) {
            idle();
            Thread.sleep(20);
        }
        idle();
        String text = notice.getText().toString();
        assertTrue("刷新失败应保留旧结果并提示失败原因: " + text, text.contains("刷新失败"));
        assertTrue("刷新失败应提示 Cookie 缺失: " + text,
                text.contains("小红书 Cookie 未配置"));
        assertEquals("刷新失败不得隐藏旧结果", View.VISIBLE,
                activity.findViewById(R.id.result_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.error_card).getVisibility());
        assertEquals("刷新失败不得删除旧缓存", entry.fetchedAt,
                load(entry.cacheKey).fetchedAt);
    }

    @Test
    public void clearInputDuringParseDropsCancelledOutcomeAndStaysCleared() throws Exception {
        String id = "7520000000000000002";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                id, System.currentTimeMillis());
        BlockingEngine engine = new BlockingEngine(entry.result);
        ParseCacheStore store = new ParseCacheStore(context);
        ParseRepository testRepository = new ParseRepository(store, engine,
                Runnable::run, Thread::sleep, System::currentTimeMillis,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        App app = (App) context;
        Field field = App.class.getDeclaredField("parseRepository");
        field.setAccessible(true);
        Object original = field.get(app);
        field.set(app, testRepository);
        try {
            MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
            idle();
            Prefs.setCookie(activity, "sessionid=demo");
            ParseFragment parse = parseFragment(activity);
            parse.fillLink(url);
            activity.findViewById(R.id.btn_parse).performClick();
            assertTrue("解析请求应在后台启动", engine.entered.await(5, TimeUnit.SECONDS));
            idle();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.status_card).getVisibility());

            activity.findViewById(R.id.btn_clear).performClick();
            idle();
            idle();

            assertEquals("清空输入框后不得被取消回调重新填充",
                    "", ((EditText) activity.findViewById(R.id.input_text)).getText().toString());
            assertEquals("清空后错误卡片不得被取消回调重新显示", View.GONE,
                    activity.findViewById(R.id.error_card).getVisibility());
            assertEquals("清空后结果卡片不得被迟到回调重新显示", View.GONE,
                    activity.findViewById(R.id.result_card).getVisibility());
            assertEquals("清空后加载状态不得残留", View.GONE,
                    activity.findViewById(R.id.status_card).getVisibility());
        } finally {
            engine.release.countDown();
            Thread.sleep(50);
            field.set(app, original);
            testRepository.close();
            store.close();
        }
    }

    @Test
    public void clearInputDuringRefreshDropsFallbackOutcomeAndStaysCleared() throws Exception {
        String id = "7520000000000000003";
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                id, System.currentTimeMillis());
        seed(entry);
        BlockingEngine engine = new BlockingEngine(entry.result);
        ParseCacheStore store = new ParseCacheStore(context);
        ParseRepository testRepository = new ParseRepository(store, engine,
                Runnable::run, Thread::sleep, System::currentTimeMillis,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        App app = (App) context;
        Field field = App.class.getDeclaredField("parseRepository");
        field.setAccessible(true);
        Object original = field.get(app);
        field.set(app, testRepository);
        try {
            MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
            idle();
            ParseFragment parse = parseFragment(activity);
            parse.fillLink(entry.normalizedUrl);
            activity.findViewById(R.id.btn_parse).performClick();
            idle();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());

            activity.findViewById(R.id.btn_cache_refresh).performClick();
            assertTrue("刷新解析请求应在后台启动", engine.entered.await(5, TimeUnit.SECONDS));
            idle();
            activity.findViewById(R.id.btn_clear).performClick();
            idle();
            idle();

            assertEquals("清空后不得因刷新取消的 fallback 重新显示旧结果", View.GONE,
                    activity.findViewById(R.id.result_card).getVisibility());
            assertEquals("清空后不得重新显示错误卡片", View.GONE,
                    activity.findViewById(R.id.error_card).getVisibility());
            assertEquals("清空后加载状态不得残留", View.GONE,
                    activity.findViewById(R.id.status_card).getVisibility());
            assertEquals("清空输入框后应为空",
                    "", ((EditText) activity.findViewById(R.id.input_text)).getText().toString());
            ParseCacheEntry stored = load(entry.cacheKey);
            assertNotNull("清空/取消不得删除旧缓存", stored);
            assertEquals("取消刷新不得改写旧缓存时间", entry.fetchedAt, stored.fetchedAt);
        } finally {
            engine.release.countDown();
            Thread.sleep(50);
            field.set(app, original);
            testRepository.close();
            store.close();
        }
    }

    @Test
    public void destroyedPageOldRequestSurvivesWhenNewPageClearsOnlyItsOwnRequest()
            throws Exception {
        String id = "7520000000000000004";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                id, System.currentTimeMillis());
        BlockingEngine engine = new BlockingEngine(entry.result);
        ParseCacheStore store = new ParseCacheStore(context);
        ParseRepository testRepository = new ParseRepository(store, engine,
                Runnable::run, Thread::sleep, System::currentTimeMillis,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        App app = (App) context;
        Field field = App.class.getDeclaredField("parseRepository");
        field.setAccessible(true);
        Object original = field.get(app);
        field.set(app, testRepository);
        try {
            ActivityController<MainActivity> controller =
                    Robolectric.buildActivity(MainActivity.class).setup();
            MainActivity first = controller.get();
            idle();
            Prefs.setCookie(first, "sessionid=demo");
            ParseFragment firstParse = parseFragment(first);
            firstParse.fillLink(url);
            first.findViewById(R.id.btn_parse).performClick();
            assertTrue("旧页面解析应在后台启动", engine.entered.await(5, TimeUnit.SECONDS));
            idle();

            // 页面销毁重建：旧 onDestroyView 不取消请求，旧 RequestHandle 继续运行。
            controller.recreate();
            idle();
            MainActivity second = controller.get();
            idle();
            ParseFragment secondParse = parseFragment(second);
            secondParse.fillLink(url);
            second.findViewById(R.id.btn_parse).performClick();
            idle();
            assertEquals("重建后同作品请求应复用旧 Flight，不得重复解析",
                    1, engine.parseCalls.get());
            assertEquals(View.VISIBLE, second.findViewById(R.id.status_card).getVisibility());

            // 新页面清空输入：只能取消新页面自己的 RequestHandle，旧请求保持运行。
            second.findViewById(R.id.btn_clear).performClick();
            idle();
            idle();
            assertEquals("新页面清空不得取消旧页面仍有效的共享 Flight",
                    0, engine.cancelCalls.get());
            assertEquals(View.GONE, second.findViewById(R.id.status_card).getVisibility());
            assertEquals(View.GONE, second.findViewById(R.id.result_card).getVisibility());

            engine.release.countDown();
            ParseCacheEntry stored = null;
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                idle();
                stored = load(entry.cacheKey);
                if (stored != null) {
                    break;
                }
                Thread.sleep(20);
            }
            idle();
            assertNotNull("旧页面请求应继续运行并写入缓存", stored);
            assertEquals("清空新页面后旧请求仍只解析一次", 1, engine.parseCalls.get());
            assertEquals("新页面保持已清空", View.GONE,
                    second.findViewById(R.id.result_card).getVisibility());
            assertEquals(View.GONE, second.findViewById(R.id.status_card).getVisibility());
        } finally {
            engine.release.countDown();
            Thread.sleep(50);
            field.set(app, original);
            testRepository.close();
            store.close();
        }
    }

    @Test
    public void downloadFailureMarksMediaStaleWithoutDeletingCache() throws Exception {
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                "7510000000000000004", System.currentTimeMillis());
        seed(entry);
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = parseFragment(activity);
        parse.fillLink(entry.normalizedUrl);
        activity.findViewById(R.id.btn_parse).performClick();
        idle();
        assertTrue(((TextView) activity.findViewById(R.id.cache_notice_text))
                .getText().toString().contains("已使用本地解析结果"));

        String mediaUrl = entry.result.douyinAweme.qualities.get(0).url;
        DownloadCenter.Task task = new DownloadCenter.Task(mediaUrl, "IMG_00001.mp4",
                entry.result.coverUrl, entry.result.title, DownloadCenter.Kind.VIDEO,
                PlatformType.DOUYIN, ".mp4", "猫の梦", entry.cacheKey);
        DownloadCenter.TaskState failed = new DownloadCenter.TaskState(task);
        failed.status = DownloadCenter.ItemStatus.FAILED;
        failed.httpStatus = 403;
        failed.mediaUrlMaybeStale = true;
        DownloadCenter.State state = new DownloadCenter.State();
        state.tasks = new ArrayList<>();
        state.tasks.add(failed);
        Method mark = ParseFragment.class.getDeclaredMethod(
                "applyStaleMediaMarks", DownloadCenter.State.class);
        mark.setAccessible(true);
        mark.invoke(parse, state);
        idle();

        ParseCacheEntry stored = load(entry.cacheKey);
        assertNotNull("标记媒体失效不得删除完整解析结果", stored);
        assertTrue(stored.hasStaleMediaUrls());
        assertTrue(stored.staleMediaUrls.contains(mediaUrl));
        assertEquals("标记失效不得丢失抖音 Quality 数据", 2,
                stored.result.douyinAweme.qualities.size());
        assertTrue(((TextView) activity.findViewById(R.id.cache_notice_text))
                .getText().toString().contains("媒体链接可能已过期"));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        assertFalse(stored.result.douyinAweme.qualities.isEmpty());
    }

    @Test
    public void doubleClickParseStartsOneRequestAndFreshSuccessThenCacheHit() throws Exception {
        String id = "7520000000000000001";
        String url = "https://www.douyin.com/video/" + id;
        ParseCacheEntry entry = ParseCacheFixtures.douyinVideoEntry(
                id, System.currentTimeMillis());
        BlockingEngine engine = new BlockingEngine(entry.result);
        ParseCacheStore store = new ParseCacheStore(context);
        ParseRepository testRepository = new ParseRepository(store, engine,
                Runnable::run, Thread::sleep, System::currentTimeMillis,
                new ParseRepository.RetryConfig(1, 1L, 1L, 1000L, 3000L));
        App app = (App) context;
        Field field = App.class.getDeclaredField("parseRepository");
        field.setAccessible(true);
        Object original = field.get(app);
        field.set(app, testRepository);
        try {
            MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
            idle();
            Prefs.setCookie(activity, "sessionid=demo");
            ParseFragment parse = parseFragment(activity);
            parse.fillLink(url);
            activity.findViewById(R.id.btn_parse).performClick();
            activity.findViewById(R.id.btn_parse).performClick();
            assertTrue("解析请求应在后台启动", engine.entered.await(5, TimeUnit.SECONDS));
            assertEquals("连续点击解析只能启动一次平台请求", 1, engine.parseCalls.get());
            engine.release.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline
                    && activity.findViewById(R.id.result_card).getVisibility() != View.VISIBLE) {
                idle();
                Thread.sleep(20);
            }
            idle();
            assertEquals(1, engine.parseCalls.get());
            assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
            String freshNotice = ((TextView) activity.findViewById(R.id.cache_notice_text))
                    .getText().toString();
            assertTrue("首次成功应显示解析成功状态: " + freshNotice,
                    freshNotice.contains("解析成功"));
            assertEquals("解析成功应清空输入框", "",
                    ((EditText) activity.findViewById(R.id.input_text)).getText().toString());

            parse.fillLink(url);
            activity.findViewById(R.id.btn_parse).performClick();
            idle();
            assertEquals("再次提交同一链接必须命中缓存且不重新请求", 1,
                    engine.parseCalls.get());
            assertTrue(((TextView) activity.findViewById(R.id.cache_notice_text))
                    .getText().toString().contains("已使用本地解析结果"));
            assertEquals(View.VISIBLE, activity.findViewById(R.id.result_card).getVisibility());
        } finally {
            field.set(app, original);
            testRepository.close();
            store.close();
        }
    }

    @Test
    public void restrictedAndRateLimitedOutcomesShowClearErrorState() throws Exception {
        MainActivity activity = Robolectric.buildActivity(MainActivity.class).setup().get();
        idle();
        ParseFragment parse = parseFragment(activity);
        Method applyOutcome = ParseFragment.class.getDeclaredMethod(
                "applyOutcome", ParseOutcome.class);
        applyOutcome.setAccessible(true);
        long now = System.currentTimeMillis();

        applyOutcome.invoke(parse, ParseOutcome.error("DOUYIN_DETAIL_FAILED",
                "需要安全验证", "ACCESS_RESTRICTED", "", 403, 0L,
                false, true, false, null, now));
        idle();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.error_card).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.result_card).getVisibility());
        String restricted = ((TextView) activity.findViewById(R.id.error_text))
                .getText().toString();
        assertTrue(restricted.contains("平台访问受限"));
        assertTrue(((TextView) activity.findViewById(R.id.error_note_text))
                .getText().toString().contains("停止自动重试"));

        applyOutcome.invoke(parse, ParseOutcome.error("DOUYIN_RATE_LIMITED",
                "请求过于频繁", "RATE_LIMITED", "", 429, 5000L,
                true, false, false, null, now));
        idle();
        String rate = ((TextView) activity.findViewById(R.id.error_text)).getText().toString();
        assertTrue(rate.contains("平台请求过于频繁"));
        assertTrue(rate.contains("5 秒后重试"));
        assertTrue(((TextView) activity.findViewById(R.id.error_note_text))
                .getText().toString().contains("暂停自动重试"));
    }

    private static final class BlockingEngine implements ParserEngine {
        final AtomicInteger parseCalls = new AtomicInteger();
        final AtomicInteger cancelCalls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final com.douyinparse.app.core.model.UnifiedParseResult result;

        BlockingEngine(com.douyinparse.app.core.model.UnifiedParseResult result) {
            this.result = result;
        }

        @Override
        public PlatformRouteResult inspect(CharSequence input) {
            return PlatformDetector.detect(input);
        }

        @Override
        public PlatformRouteResult resolveRedirect(PlatformRouteResult route) {
            return route;
        }

        @Override
        public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                          AtomicBoolean cancelFlag) {
            parseCalls.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ParserResult.success(PlatformType.DOUYIN, result);
        }

        @Override
        public void cancel() {
            cancelCalls.incrementAndGet();
        }
    }

    private void seed(ParseCacheEntry entry) {
        ParseCacheStore store = new ParseCacheStore(context);
        try {
            assertTrue(store.put(entry,
                    Arrays.asList(entry.originalUrl, entry.normalizedUrl, entry.resolvedUrl),
                    System.currentTimeMillis()));
        } finally {
            store.close();
        }
    }

    private ParseCacheEntry load(String cacheKey) {
        ParseCacheStore store = new ParseCacheStore(context);
        try {
            return store.findByKey(cacheKey, System.currentTimeMillis());
        } finally {
            store.close();
        }
    }

    private static ParseFragment parseFragment(MainActivity activity) {
        ParseFragment fragment = (ParseFragment) activity.getSupportFragmentManager()
                .findFragmentByTag("parse");
        assertNotNull(fragment);
        return fragment;
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
}