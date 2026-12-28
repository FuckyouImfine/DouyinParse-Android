package com.douyinparse.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import android.content.Context;
import android.media.MediaPlayer;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LivePhotoCacheTest {

    @Before
    public void setUp() {
        LivePhotoView.clearPreparedCache();
    }

    @After
    public void tearDown() {
        LivePhotoView.clearPreparedCache();
    }

    @Test
    public void preparedPlayerIsReusedByUrlAndRemovedOnTake() {
        MediaPlayer player = new MediaPlayer();
        LivePhotoView.putCachedPlayer("https://cdn.example/live-a.mp4", player);
        assertSame(player, LivePhotoView.takeCachedPlayer("https://cdn.example/live-a.mp4"));
        assertNull("取出后不应重复复用同一播放器实例",
                LivePhotoView.takeCachedPlayer("https://cdn.example/live-a.mp4"));
    }

    @Test
    public void cacheKeepsAtMostThreePlayersAndEvictsOldest() {
        MediaPlayer first = new MediaPlayer();
        MediaPlayer second = new MediaPlayer();
        MediaPlayer third = new MediaPlayer();
        MediaPlayer fourth = new MediaPlayer();
        LivePhotoView.putCachedPlayer("https://cdn.example/1.mp4", first);
        LivePhotoView.putCachedPlayer("https://cdn.example/2.mp4", second);
        LivePhotoView.putCachedPlayer("https://cdn.example/3.mp4", third);
        LivePhotoView.putCachedPlayer("https://cdn.example/4.mp4", fourth);

        assertNull("超过上限应淘汰最早缓存的播放器",
                LivePhotoView.takeCachedPlayer("https://cdn.example/1.mp4"));
        assertSame(second, LivePhotoView.takeCachedPlayer("https://cdn.example/2.mp4"));
        assertSame(third, LivePhotoView.takeCachedPlayer("https://cdn.example/3.mp4"));
        assertSame(fourth, LivePhotoView.takeCachedPlayer("https://cdn.example/4.mp4"));
    }

    @Test
    public void stopDetachesPreparedPlayerIntoCacheForNextOpen() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        LivePhotoView view = new LivePhotoView(context);
        MediaPlayer player = new MediaPlayer();
        String url = "https://cdn.example/live-stop.mp4";
        setField(view, "player", player);
        setField(view, "prepared", true);
        setField(view, "activeUrl", url);

        view.stop();

        assertSame("关闭/隐藏预览时应把已准备的播放器暂存缓存，供下次打开复用",
                player, LivePhotoView.takeCachedPlayer(url));
    }

    @Test
    public void cacheDoesNotKeepDuplicateEntriesForSameUrl() {
        MediaPlayer oldPlayer = new MediaPlayer();
        MediaPlayer newPlayer = new MediaPlayer();
        LivePhotoView.putCachedPlayer("https://cdn.example/live.mp4", oldPlayer);
        LivePhotoView.putCachedPlayer("https://cdn.example/live.mp4", newPlayer);
        assertSame(newPlayer, LivePhotoView.takeCachedPlayer("https://cdn.example/live.mp4"));
        assertEquals(0, LivePhotoView.cachedPlayerCountForTest());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}