package com.douyinparse.app.core.parser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.core.model.UnifiedParseResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.parser.XhsException;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Stage 1B：P2-01/P2-05 统一解析器并发取消、旧回调丢弃与 Adapter 异常隔离。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class UnifiedParserStage1Test {

    private static final class CapturingAdapter implements ParserAdapter {
        final List<Callback> callbacks = new ArrayList<>();
        boolean supportResult = true;
        boolean throwOnSupports;
        boolean throwOnParse;
        boolean throwOnCancel;
        int cancelCount;

        @Override
        public boolean supports(String normalizedUrl) {
            if (throwOnSupports) {
                throw new IllegalStateException("supports boom");
            }
            return supportResult;
        }

        @Override
        public void parse(String normalizedUrl, Callback callback) {
            if (throwOnParse) {
                throw new IllegalStateException("parse boom");
            }
            callbacks.add(callback);
        }

        @Override
        public void cancel() {
            cancelCount++;
            if (throwOnCancel) {
                throw new IllegalStateException("cancel boom");
            }
        }

        @Override
        public PlatformType getPlatformType() {
            return PlatformType.DOUYIN;
        }
    }

    @Test
    public void supportsSynchronousExceptionBecomesFailureResult() {
        CapturingAdapter adapter = new CapturingAdapter();
        adapter.throwOnSupports = true;
        UnifiedParser parser = new UnifiedParser(adapter);
        List<ParserResult> results = new ArrayList<>();
        parser.parse("https://www.douyin.com/video/1", results::add);
        assertEquals(1, results.size());
        assertFalse(results.get(0).success);
        assertEquals("ADAPTER_EXCEPTION", results.get(0).errorCode);
        assertEquals("supports boom", results.get(0).errorMessage);
        assertEquals(0, adapter.callbacks.size());
    }

    @Test
    public void parseSynchronousExceptionBecomesFailureResult() {
        CapturingAdapter adapter = new CapturingAdapter();
        adapter.throwOnParse = true;
        UnifiedParser parser = new UnifiedParser(adapter);
        List<ParserResult> results = new ArrayList<>();
        parser.parse("https://www.douyin.com/video/1", results::add);
        assertEquals(1, results.size());
        assertFalse(results.get(0).success);
        assertEquals("ADAPTER_EXCEPTION", results.get(0).errorCode);
        assertEquals("parse boom", results.get(0).errorMessage);
    }

    @Test
    public void cancelExceptionIsIsolatedAndNewParseStillStarts() {
        CapturingAdapter adapter = new CapturingAdapter();
        adapter.throwOnCancel = true;
        UnifiedParser parser = new UnifiedParser(adapter);
        List<ParserResult> first = new ArrayList<>();
        List<ParserResult> second = new ArrayList<>();
        parser.parse("https://www.douyin.com/video/1", first::add);
        parser.parse("https://www.douyin.com/video/2", second::add);
        assertEquals("新解析必须仍能启动", 2, adapter.callbacks.size());
        assertTrue(adapter.cancelCount >= 1);

        // 旧请求的迟到回调必须被 generation 丢弃
        adapter.callbacks.get(0).onResult(success());
        assertTrue(first.isEmpty());
        adapter.callbacks.get(1).onResult(success());
        assertEquals(1, second.size());
        assertTrue(second.get(0).success);

        // cancel 本身抛异常也不得逸出；取消后迟到回调同样丢弃
        parser.cancel();
        adapter.callbacks.get(1).onResult(success());
        assertEquals(1, second.size());
    }

    @Test
    public void callbackExceptionIsIsolated() {
        CapturingAdapter adapter = new CapturingAdapter();
        UnifiedParser parser = new UnifiedParser(adapter);
        AtomicInteger calls = new AtomicInteger();
        parser.parse("https://www.douyin.com/video/1", result -> {
            calls.incrementAndGet();
            throw new IllegalStateException("callback boom");
        });
        adapter.callbacks.get(0).onResult(success());
        assertEquals(1, calls.get());
    }

    @Test
    public void xhsIntegratedAdapterSwallowsCallbackExceptionWithoutSecondCallback() throws Exception {
        // 使用集成构造 + 真实异常路径（Fetcher 抛出网络异常），验证生产适配器异步回调异常隔离。
        XhsParserAdapter adapter = new XhsParserAdapter(
                (url, cookie) -> {
                    throw new XhsException("XHS_NETWORK_ERROR", "network boom");
                },
                () -> "web_session=xhs-only");
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch latched = new CountDownLatch(1);
        AtomicReference<ParserResult> result = new AtomicReference<>();
        adapter.parse("https://www.xiaohongshu.com/explore/65a1", r -> {
            result.set(r);
            calls.incrementAndGet();
            latched.countDown();
            throw new IllegalStateException("callback boom");
        });
        assertTrue("集成适配器应回调一次失败结果", latched.await(5, TimeUnit.SECONDS));
        Thread.sleep(100);
        assertEquals("回调异常不得触发二次回调", 1, calls.get());
        assertNotNull(result.get());
        assertFalse(result.get().success);
        assertEquals("XHS_NETWORK_ERROR", result.get().errorCode);
    }

    private static ParserResult success() {
        return ParserResult.success(PlatformType.DOUYIN, new UnifiedParseResult());
    }
}
