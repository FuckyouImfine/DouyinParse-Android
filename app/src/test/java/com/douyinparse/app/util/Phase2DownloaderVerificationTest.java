package com.douyinparse.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

/** P1-04：MediaStore 发布后名称/唯一性/路径/记录身份校验失败必须失败关闭并正确分类。 */
public class Phase2DownloaderVerificationTest {

    private static final String NAME = "IMG_48317.jpg";
    private static final String PATH = "Pictures/猫の梦/";

    private static Downloader.DownloadFailureException expectFailure(long expectedId, String expectedName,
                                                                    String expectedPath, int count,
                                                                    long actualId, String actualName,
                                                                    String actualPath) {
        try {
            Downloader.validateMediaStorePostInsert(expectedId, expectedName, expectedPath,
                    count, actualId, actualName, actualPath);
            fail("校验必须失败 count=" + count);
            return null;
        } catch (Downloader.DownloadFailureException expected) {
            return expected;
        } catch (Exception other) {
            fail("必须抛出 DownloadFailureException，实际: " + other);
            return null;
        }
    }

    @Test
    public void matchingUniquePendingRecordPasses() throws Exception {
        Downloader.validateMediaStorePostInsert(101L, NAME, PATH, 1, 101L, NAME, PATH);
    }

    @Test
    public void mismatchedActualNameIsNameConflict() {
        Downloader.DownloadFailureException e = expectFailure(
                101L, NAME, PATH, 1, 101L, "IMG_99999.jpg", PATH);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT, e.code);
    }

    @Test
    public void zeroRecordsIsVerifyFailureNotNameConflict() {
        Downloader.DownloadFailureException e = expectFailure(
                101L, NAME, PATH, 0, -1L, null, null);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, e.code);
    }

    @Test
    public void multipleSameNameRecordsIsTrueNameConflict() {
        for (int count : new int[]{2, 3}) {
            Downloader.DownloadFailureException e = expectFailure(
                    101L, NAME, PATH, count, 101L, NAME, PATH);
            assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_NAME_CONFLICT, e.code);
        }
    }

    @Test
    public void mismatchedRelativePathIsVerifyFailure() {
        Downloader.DownloadFailureException e = expectFailure(
                101L, NAME, PATH, 1, 101L, NAME, "Pictures/红书解析/");
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, e.code);
    }

    @Test
    public void mismatchedInsertedIdIsVerifyFailure() {
        Downloader.DownloadFailureException e = expectFailure(
                101L, NAME, PATH, 1, 202L, NAME, PATH);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, e.code);
    }

    @Test
    public void missingDisplayNameOrRelativePathIsVerifyFailure() {
        Downloader.DownloadFailureException noName = expectFailure(
                101L, NAME, PATH, 1, 101L, null, PATH);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, noName.code);

        Downloader.DownloadFailureException emptyName = expectFailure(
                101L, NAME, PATH, 1, 101L, "", PATH);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, emptyName.code);

        Downloader.DownloadFailureException noPath = expectFailure(
                101L, NAME, PATH, 1, 101L, NAME, null);
        assertEquals(Downloader.DownloadFailureException.Code.MEDIASTORE_VERIFY_FAILED, noPath.code);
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