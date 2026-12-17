package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.os.Environment;

import com.douyinparse.app.download.DownloadNamingPolicy;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Stage 1B：P1-04 旧版文件发布状态、媒体库可见性区分与失败临时文件清理。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class DownloaderStage1Test {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    @Test
    public void legacySavePublishesVerifiedFileAndDoesNotClaimMediaLibraryVisibility() throws Exception {
        byte[] data = new byte[]{1, 2, 3, 4, 5};
        Downloader.SavedFile saved = Downloader.save(context,
                new ByteArrayInputStream(data), ".jpg", "image/jpeg", true,
                data.length, "猫の梦", null);

        assertEquals(data.length, saved.bytes);
        assertTrue("发布状态必须是 PUBLISH_VERIFIED 或 NON_ATOMIC_FALLBACK，实际: "
                        + saved.publishState,
                "PUBLISH_VERIFIED".equals(saved.publishState)
                        || "NON_ATOMIC_FALLBACK".equals(saved.publishState));
        assertFalse("旧版公共目录路径仅异步请求扫描，不得宣称媒体库已确认可见",
                saved.mediaLibraryVisibilityConfirmed);
        assertFalse(saved.tempCleanupFailed);
        assertTrue(DownloadNamingPolicy.isValidFileName(saved.fileName));

        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES), "猫の梦");
        File published = new File(dir, saved.fileName);
        assertTrue("正式文件必须存在", published.exists());
        assertEquals(data.length, published.length());
        assertNoTempLeftovers(dir);
        assertTrue(published.delete());
    }

    @Test
    public void failedSaveCleansTempFileAndPropagatesOriginalError() throws Exception {
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES), "猫の梦");
        assertTrue(dir.exists() || dir.mkdirs());
        InputStream failing = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ < 3) {
                    return 1;
                }
                throw new IOException("network reset");
            }
        };
        try {
            Downloader.save(context, failing, ".jpg", "image/jpeg", true, 100, "猫の梦", null);
            fail("输入流异常必须使保存失败");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("network reset"));
        }
        assertNoTempLeftovers(dir);
    }

    @Test
    public void savedFileCarriesPublishDiagnosticAndVisibilityFields() {
        Downloader.SavedFile saved = new Downloader.SavedFile(
                "IMG_12345.jpg", 10, false, true, true,
                "NON_ATOMIC_FALLBACK", "diag", false);
        assertEquals("NON_ATOMIC_FALLBACK", saved.publishState);
        assertEquals("diag", saved.diagnostic);
        assertFalse(saved.mediaLibraryVisibilityConfirmed);
        assertTrue(saved.visibilityRisk);
        assertTrue(saved.tempCleanupFailed);
        assertFalse(saved.atomicPublish);

        Downloader.SavedFile mediaStore = new Downloader.SavedFile(
                "IMG_54321.jpg", 10, true, false, false,
                "MEDIASTORE_VERIFIED", "", true);
        assertTrue(mediaStore.mediaLibraryVisibilityConfirmed);
        assertTrue(mediaStore.atomicPublish);
    }

    private static void assertNoTempLeftovers(File dir) {
        File[] leftovers = dir.listFiles((d, name) -> name.startsWith(".dl_tmp_"));
        assertTrue("失败/完成后不得残留临时文件", leftovers == null || leftovers.length == 0);
    }
}
