package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * App 生产装配烟雾测试：确认真实 Application 装配了统一解析器、缓存仓库和生产集成的小红书适配器，
 * 并通过空 Cookie 路径验证 XHS_COOKIE_MISSING 而不是旧占位 XHS_NOT_INTEGRATED。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AppAssemblySmokeTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("xhs_platform_cookie", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    @Test
    public void appWiresUnifiedParserCacheAndIntegratedXhsAdapter() throws Exception {
        Application application = ApplicationProvider.getApplicationContext();
        assertTrue(application instanceof App);
        assertNotNull(App.api());
        assertNotNull(App.parser());
        assertNotNull(App.cacheRepository());
        assertTrue(App.parser().inspect("https://www.xiaohongshu.com/explore/65a1").isSuccess());

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ParserResult> holder = new AtomicReference<>();
        App.parser().parse("https://www.xiaohongshu.com/explore/65a1", result -> {
            holder.set(result);
            latch.countDown();
        });
        assertTrue("生产小红书适配器应异步返回结果", latch.await(5, TimeUnit.SECONDS));
        ParserResult result = holder.get();
        assertNotNull(result);
        assertFalse(result.success);
        assertEquals("生产装配必须走集成适配器而非旧占位构造器",
                XhsParserAdapter.ERROR_COOKIE_MISSING, result.errorCode);
        assertNull(result.data);
    }
}