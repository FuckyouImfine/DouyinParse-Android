package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.douyinparse.app.util.DouyinLinks;

import org.junit.Test;

public class DouyinLinksTest {

    @Test
    public void extractsShortLinkFromShareText() {
        String shareText = "7.43 复制打开抖音，看看【猫猫摄影师的作品】 "
                + "https://v.douyin.com/iAbC123/ 复制此链接";

        assertEquals("https://v.douyin.com/iAbC123/", DouyinLinks.extract(shareText));
    }

    @Test
    public void extractsBareLinkAndTrimsChinesePunctuation() {
        assertEquals("v.douyin.com/iAbC123/",
                DouyinLinks.extract("链接是 v.douyin.com/iAbC123/，快去看"));
    }

    @Test
    public void extractsFullWebUrl() {
        String url = "https://www.douyin.com/video/7300000000000000000?"
                + "previous_page=web_code_link";

        assertEquals(url, DouyinLinks.extract("前缀 " + url + " 后缀"));
    }

    @Test
    public void ignoresNonDouyinUrls() {
        assertNull(DouyinLinks.extract("https://github.com/example/project"));
        assertNull(DouyinLinks.extract("普通文本，没有链接"));
        assertNull(DouyinLinks.extract(""));
    }

    @Test
    public void validatesOfficialShortLinkAndShareText() {
        DouyinLinks.ValidationResult shortLink =
                DouyinLinks.validate("https://v.douyin.com/sEr2uLcMDe0/");
        assertTrue(shortLink.isValid());
        assertEquals("v.douyin.com", shortLink.host);
        assertEquals("https://v.douyin.com/sEr2uLcMDe0/", shortLink.normalizedUrl);

        String shareText = "7.43 复制打开抖音，看看【猫猫摄影师】的作品 "
                + "https://v.douyin.com/sEr2uLcMDe0/ 复制此链接";
        DouyinLinks.ValidationResult fromShare = DouyinLinks.validate(shareText);
        assertTrue(fromShare.isValid());
        assertEquals("https://v.douyin.com/sEr2uLcMDe0/", fromShare.rawUrl);
        assertEquals("https://v.douyin.com/sEr2uLcMDe0/", fromShare.normalizedUrl);

        DouyinLinks.ValidationResult fullWeb =
                DouyinLinks.validate("https://www.douyin.com/video/7300000000000000000");
        assertTrue(fullWeb.isValid());
        assertEquals("www.douyin.com", fullWeb.host);

        DouyinLinks.ValidationResult bare = DouyinLinks.validate("v.douyin.com/iAbC123/");
        assertTrue(bare.isValid());
        assertEquals("v.douyin.com/iAbC123/", bare.rawUrl);
        assertEquals("https://v.douyin.com/iAbC123/", bare.normalizedUrl);

        DouyinLinks.ValidationResult ies = DouyinLinks.validate("https://www.iesdouyin.com/share/video/1/");
        assertTrue(ies.isValid());
    }

    @Test
    public void rejectsEmptyPlainTextAndMalformedUrls() {
        assertEquals(DouyinLinks.Status.EMPTY, DouyinLinks.validate(null).status);
        assertEquals(DouyinLinks.Status.EMPTY, DouyinLinks.validate("   ").status);
        assertEquals(DouyinLinks.Status.INVALID, DouyinLinks.validate("普通文本，没有链接").status);
        assertEquals(DouyinLinks.Status.INVALID, DouyinLinks.validate("https://").status);
        assertEquals(DouyinLinks.Status.INVALID, DouyinLinks.validate("ftp://v.douyin.com/iAbC123/").status);
        assertEquals(DouyinLinks.Status.INVALID, DouyinLinks.validate("just some words").status);
    }

    @Test
    public void rejectsNonDouyinAndForgedHosts() {
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://www.bilibili.com/");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://douyin.com.example.com/");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://example.com/?url=douyin.com");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://douyin.com@evil.com/");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://evil.douyin.com/");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://www.douyin.com.evil.com/");
        assertStatus(DouyinLinks.Status.NON_DOUYIN, "https://evil.com/douyin.com");
        assertFalse(DouyinLinks.containsDouyinLink("https://example.com/?url=douyin.com"));
    }

    @Test
    public void rejectsInputWithMultipleCandidateLinks() {
        assertStatus(DouyinLinks.Status.MIXED,
                "https://v.douyin.com/sEr2uLcMDe0/ https://www.bilibili.com/");
        assertStatus(DouyinLinks.Status.MIXED,
                "看看这个 https://www.douyin.com/video/1 还有 https://v.douyin.com/iAbC123/");
        assertStatus(DouyinLinks.Status.MIXED,
                "https://example.com/?url=douyin.com 以及 v.douyin.com/iAbC123/");
        assertNull(DouyinLinks.extract("https://v.douyin.com/sEr2uLcMDe0/ https://www.bilibili.com/"));
    }

    private static void assertStatus(DouyinLinks.Status expected, String input) {
        DouyinLinks.ValidationResult result = DouyinLinks.validate(input);
        assertEquals("input=" + input, expected, result.status);
        assertFalse(result.isValid());
        assertNull(result.normalizedUrl);
    }
}
