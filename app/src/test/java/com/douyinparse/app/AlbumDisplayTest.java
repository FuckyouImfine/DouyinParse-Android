package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.douyinparse.app.core.Album;

import org.junit.Test;

public class AlbumDisplayTest {

    @Test
    public void ordinaryAlbumHasNoLiveVideoPair() {
        Album album = new Album();
        album.urls.add("https://example.com/a.jpg");

        assertSame(album.urls, album.displayUrls());
        assertNull(album.liveVideoPairAt(0, "https://example.com/a.jpg"));
    }

    @Test
    public void liveAlbumReturnsAlignedVideoPair() {
        Album album = new Album();
        album.live = true;
        album.urls.add("https://example.com/live-1.mp4");
        album.coverUrls.add("https://example.com/cover-1.jpg");

        assertEquals("https://example.com/cover-1.jpg", album.displayUrls().get(0));
        assertEquals("https://example.com/live-1.mp4",
                album.liveVideoPairAt(0, "https://example.com/cover-1.jpg"));
    }

    @Test
    public void liveFallbackDoesNotDuplicateSameMedia() {
        Album album = new Album();
        album.live = true;
        album.urls.add("https://example.com/motion.gif");
        album.coverUrls.add("https://example.com/motion.gif");

        assertNull(album.liveVideoPairAt(0, "https://example.com/motion.gif"));
    }

    @Test
    public void mismatchedPreviewIndexDoesNotReturnVideo() {
        Album album = new Album();
        album.live = true;
        album.urls.add("https://example.com/live-1.mp4");

        assertNull(album.liveVideoPairAt(0, "https://example.com/other.jpg"));
    }
}
