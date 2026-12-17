package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;

/** P1-04：MediaStore 发布后名称/唯一性校验失败必须失败关闭。 */
public class Phase2DownloaderVerificationTest {

    @Test
    public void matchingUniquePostInsertPasses() throws Exception {
        Downloader.validateMediaStorePostInsert("IMG_48317.jpg", "IMG_48317.jpg", 1);
    }

    @Test
    public void mismatchedActualNameFailsClosed() {
        try {
            Downloader.validateMediaStorePostInsert("IMG_48317.jpg", "IMG_99999.jpg", 1);
            fail("MediaStore 返回名不一致必须异常");
        } catch (IOException expected) {
            assertEquals(true, expected.getMessage().contains("MEDIASTORE_NAME_CONFLICT"));
        }
    }

    @Test
    public void zeroOrMultipleSameNameRecordsFailClosed() {
        for (int count : new int[]{0, 2, 3}) {
            try {
                Downloader.validateMediaStorePostInsert("IMG_48317.jpg", "IMG_48317.jpg", count);
                fail("同名记录数不是唯一时必须异常 count=" + count);
            } catch (IOException expected) {
                assertEquals(true, expected.getMessage().contains("MEDIASTORE_NAME_CONFLICT"));
            }
        }
    }

    @Test
    public void publishVerifyExceptionCarriesFailClosedState() {
        Downloader.PublishVerifyException ex =
                new Downloader.PublishVerifyException("publish mismatch", false);
        assertEquals("PUBLISH_VERIFY_FAILED", Downloader.PublishVerifyException.STATE);
        assertEquals(false, ex.ownershipConfirmed);
        assertEquals(true, ex.getMessage().contains("publish mismatch"));
    }
}