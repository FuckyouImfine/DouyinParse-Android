package com.douyinparse.app.cache;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ParseSingleFlightTest {

    @Test
    public void cancelOneListenerKeepsFlightAndOtherListenerReceivesResult() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        ParseSingleFlight.Join<String> joinA = singleFlight.join("douyin:1", first::add);
        ParseSingleFlight.Join<String> joinB = singleFlight.join("douyin:1", second::add);

        assertTrue(joinA.owner);
        assertFalse(joinB.owner);
        ParseSingleFlight.CancelHandle<String> cancelled = singleFlight.prepareCancel(joinA);
        assertNotNull(cancelled);
        assertFalse(cancelled.flightEmpty);
        assertTrue(singleFlight.isInFlight("douyin:1"));

        cancelled.deliver("cancelled");
        assertEquals(Arrays.asList("cancelled"), first);
        assertTrue(singleFlight.complete(joinB.flight, "success"));
        assertEquals(Arrays.asList("success"), second);
        assertEquals(Arrays.asList("cancelled"), first);
        assertEquals(0, singleFlight.inFlightCount());
    }

    @Test
    public void cancelLastListenerReleasesFlightAndLateCompleteIsNoop() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> first = new ArrayList<>();
        List<String> last = new ArrayList<>();
        ParseSingleFlight.Join<String> joinA = singleFlight.join("xhs:2", first::add);
        ParseSingleFlight.Join<String> joinB = singleFlight.join("xhs:2", last::add);

        ParseSingleFlight.CancelHandle<String> cancelledA = singleFlight.prepareCancel(joinA);
        assertNotNull(cancelledA);
        assertFalse(cancelledA.flightEmpty);
        ParseSingleFlight.CancelHandle<String> cancelledB = singleFlight.prepareCancel(joinB);
        assertNotNull(cancelledB);
        assertTrue(cancelledB.flightEmpty);
        assertFalse(singleFlight.isInFlight("xhs:2"));
        assertEquals(0, singleFlight.inFlightCount());

        cancelledB.deliver("cancelled-b");
        cancelledA.deliver("cancelled-a");
        assertFalse(singleFlight.complete(joinB.flight, "late-success"));
        assertEquals(Arrays.asList("cancelled-a"), first);
        assertEquals(Arrays.asList("cancelled-b"), last);
    }

    @Test
    public void prepareCompleteDefersCallbackAndPublishesFinalValueForParentLookup() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> events = new ArrayList<>();
        ParseSingleFlight.Join<String> join = singleFlight.join("douyin:4", v -> events.add("done:" + v));

        ParseSingleFlight.Completion<String> completion =
                singleFlight.prepareComplete(join.flight, "saved");
        assertTrue(completion.isCompleted());
        assertTrue(join.flight.isFinished());
        assertEquals("saved", join.flight.finalValue());
        assertTrue("prepareComplete 不得在调用线程锁内执行监听者回调", events.isEmpty());
        assertNull(singleFlight.prepareCancel(join));
        assertEquals(0, singleFlight.inFlightCount());

        completion.notifyListeners("saved");
        assertEquals(Arrays.asList("done:saved"), events);
        assertFalse(singleFlight.complete(join.flight, "late"));
    }

    @Test
    public void completeWinsBeforeCancelAndCancelAfterCompleteReturnsNull() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> values = new ArrayList<>();
        ParseSingleFlight.Join<String> join = singleFlight.join("douyin:3", values::add);

        assertTrue(singleFlight.complete(join.flight, "success"));
        assertNull(singleFlight.prepareCancel(join));
        assertFalse(singleFlight.complete(join.flight, "duplicate"));
        assertEquals(Arrays.asList("success"), values);
        assertEquals(0, singleFlight.inFlightCount());
    }

    @Test
    public void activeRefreshRegistrationRejectsCacheCompletionUntilNetworkCompletes() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> submitValues = new ArrayList<>();
        List<String> refreshValues = new ArrayList<>();
        ParseSingleFlight.Join<String> submit = singleFlight.join("douyin:5", submitValues::add);
        ParseSingleFlight.Join<String> refresh =
                singleFlight.join("douyin:5", refreshValues::add, true);

        assertTrue(submit.owner);
        assertFalse(refresh.owner);
        ParseSingleFlight.CacheDecision<String> cacheDecision =
                singleFlight.prepareCompleteFromCache(refresh.flight, "from-cache");
        assertTrue(cacheDecision.mustContinueParse());
        assertFalse(cacheDecision.isCompleted());
        assertFalse(refresh.flight.isFinished());
        assertTrue(singleFlight.isInFlight("douyin:5"));

        ParseSingleFlight.Completion<String> completion =
                singleFlight.prepareComplete(refresh.flight, "network");
        assertTrue(completion.isCompleted());
        assertTrue(submitValues.isEmpty());
        assertTrue(refreshValues.isEmpty());
        completion.notifyListeners("network");
        assertEquals(Arrays.asList("network"), submitValues);
        assertEquals(Arrays.asList("network"), refreshValues);
        assertEquals(0, singleFlight.inFlightCount());
    }

    @Test
    public void cancellingRefreshRegistrationRevokesCacheBlockOnlyWhenNoRefreshRemains() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> submitValues = new ArrayList<>();
        List<String> refreshOneValues = new ArrayList<>();
        List<String> refreshTwoValues = new ArrayList<>();
        ParseSingleFlight.Join<String> submit = singleFlight.join("xhs:5", submitValues::add);
        ParseSingleFlight.Join<String> refreshOne =
                singleFlight.join("xhs:5", refreshOneValues::add, true);
        ParseSingleFlight.Join<String> refreshTwo =
                singleFlight.join("xhs:5", refreshTwoValues::add, true);

        ParseSingleFlight.CancelHandle<String> firstCancel =
                singleFlight.prepareCancel(refreshOne);
        assertNotNull(firstCancel);
        assertFalse(firstCancel.flightEmpty);
        // 仍有 refreshTwo，缓存短路必须继续被阻止。
        ParseSingleFlight.CacheDecision<String> blocked =
                singleFlight.prepareCompleteFromCache(submit.flight, "cache");
        assertTrue(blocked.mustContinueParse());
        assertFalse(blocked.isCompleted());

        ParseSingleFlight.CancelHandle<String> secondCancel =
                singleFlight.prepareCancel(refreshTwo);
        assertNotNull(secondCancel);
        assertFalse(secondCancel.flightEmpty);
        // 最后一个有效 refresh 已摘除，普通 submit 可走缓存完成。
        ParseSingleFlight.CacheDecision<String> allowed =
                singleFlight.prepareCompleteFromCache(submit.flight, "cache");
        assertFalse(allowed.mustContinueParse());
        assertTrue(allowed.isCompleted());
        firstCancel.deliver("cancelled-1");
        secondCancel.deliver("cancelled-2");
        allowed.completion().notifyListeners("cache");
        assertEquals(Arrays.asList("cache"), submitValues);
        assertEquals(Arrays.asList("cancelled-1"), refreshOneValues);
        assertEquals(Arrays.asList("cancelled-2"), refreshTwoValues);
        assertEquals(0, singleFlight.inFlightCount());
    }

    @Test
    public void prepareCompleteFromCacheIsIdempotentAndDefersNotificationOutsideLock() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> values = new ArrayList<>();
        ParseSingleFlight.Join<String> join = singleFlight.join("douyin:6", values::add);

        ParseSingleFlight.CacheDecision<String> first =
                singleFlight.prepareCompleteFromCache(join.flight, "cache");
        assertFalse(first.mustContinueParse());
        assertTrue(first.isCompleted());
        assertTrue(join.flight.isFinished());
        assertEquals("cache", join.flight.finalValue());
        assertTrue("缓存完成判定不得在锁内执行监听者回调", values.isEmpty());

        ParseSingleFlight.CacheDecision<String> duplicate =
                singleFlight.prepareCompleteFromCache(join.flight, "second-cache");
        assertFalse(duplicate.mustContinueParse());
        assertFalse(duplicate.isCompleted());
        assertFalse(singleFlight.prepareComplete(join.flight, "late-network").isCompleted());
        assertNull(singleFlight.prepareCancel(join));

        first.completion().notifyListeners("cache");
        first.completion().notifyListeners("cache");
        assertEquals(Arrays.asList("cache"), values);
        assertEquals(0, singleFlight.inFlightCount());
    }

    @Test
    public void refreshJoiningAfterCacheCompletionCreatesOwnNewOwnerFlight() {
        ParseSingleFlight<String> singleFlight = new ParseSingleFlight<>();
        List<String> submitValues = new ArrayList<>();
        List<String> refreshValues = new ArrayList<>();
        ParseSingleFlight.Join<String> submit = singleFlight.join("douyin:7", submitValues::add);

        ParseSingleFlight.CacheDecision<String> decision =
                singleFlight.prepareCompleteFromCache(submit.flight, "cache");
        assertTrue(decision.isCompleted());
        decision.completion().notifyListeners("cache");

        ParseSingleFlight.Join<String> refresh =
                singleFlight.join("douyin:7", refreshValues::add, true);
        assertTrue(refresh.owner);
        assertNotNull(refresh.flight);
        assertFalse(refresh.flight == submit.flight);
        assertTrue(singleFlight.complete(refresh.flight, "fresh"));
        assertEquals(Arrays.asList("cache"), submitValues);
        assertEquals(Arrays.asList("fresh"), refreshValues);
        assertEquals(0, singleFlight.inFlightCount());
    }
}