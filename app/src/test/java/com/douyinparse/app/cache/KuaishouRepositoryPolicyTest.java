package com.douyinparse.app.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KuaishouRepositoryPolicyTest {

    private static final String URL = "https://www.kuaishou.com/short-video/123456789012345678";

    private Context context;
    private ParseCacheStore store;
    private ParseRepository repository;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.deleteDatabase(ParseCacheStore.DB_NAME);
        store = new ParseCacheStore(context);
    }

    @After
    public void tearDown() {
        if (repository != null) {
            repository.close();
        }
        context.deleteDatabase(ParseCacheStore.DB_NAME);
    }

    @Test
    public void kuaishouDisablesGenericRetryAndNeverUsesShortOuterTimeout() throws Exception {
        RecordingEngine engine = new RecordingEngine();
        List<Long> sleeps = new ArrayList<>();
        repository = new ParseRepository(store, engine, Runnable::run, sleeps::add,
                () -> 1700000000000L,
                new ParseRepository.RetryConfig(3, 1L, 8L, 5000L, 1000L), null);
        BlockingQueue<ParseOutcome> outcomes = new LinkedBlockingQueue<>();
        repository.submit(URL, outcomes::offer);

        ParseOutcome terminal = null;
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            ParseOutcome outcome = outcomes.poll(1, TimeUnit.SECONDS);
            if (outcome == null) {
                continue;
            }
            if (outcome.type != ParseOutcome.Type.LOADING) {
                terminal = outcome;
                break;
            }
        }
        assertNotNull(terminal);
        assertEquals(ParseOutcome.Type.ERROR, terminal.type);
        assertEquals(1, engine.attempts.get());
        assertTrue("sleeps=" + sleeps, sleeps.isEmpty());
        assertEquals(1, engine.timeouts.size());
        assertTrue("timeout=" + engine.timeouts.get(0),
                engine.timeouts.get(0) >= 15_000L);
        assertFalse(engine.cancelled.get());
    }

    private static final class RecordingEngine implements ParserEngine {
        final AtomicInteger attempts = new AtomicInteger();
        final List<Long> timeouts = new ArrayList<>();
        final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public PlatformRouteResult inspect(CharSequence input) {
            return PlatformDetector.detect(input);
        }

        @Override
        public PlatformRouteResult resolveRedirect(PlatformRouteResult route) {
            return PlatformRedirectResolver.resolveIfNeeded(route,
                    new PlatformRedirectResolver.OkHttpHopFetcher());
        }

        @Override
        public ParserResult parseBlocking(PlatformRouteResult resolvedRoute, long timeoutMs,
                                          AtomicBoolean cancelFlag) {
            attempts.incrementAndGet();
            timeouts.add(timeoutMs);
            return ParserResult.failureWithMeta(PlatformType.KUAISHOU, "KUAISHOU_NETWORK_ERROR",
                    "合成网络错误", 0, "", false, false, "NETWORK");
        }

        @Override
        public void cancel() {
            cancelled.set(true);
        }
    }
}