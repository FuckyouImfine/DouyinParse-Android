package com.douyinparse.app.core.cookie;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Stage 1B：P1-02 Cookie Domain/子域/Path/多 Cookie 清理条目回归。 */
public class DouyinCookieProviderStage1Test {

    @Test
    public void cleanupEntriesCoverDomainSubdomainsPathsAndMultipleCookies() {
        Map<String, String> cookies = new HashMap<>();
        cookies.put("https://www.douyin.com/", "sessionid=abc; custom_track=1");
        cookies.put("https://m.douyin.com/", "odin_tt=2");
        cookies.put("https://www.douyin.com/passport/", "sessionid=abc; passport_extra=xyz");
        cookies.put("https://douyin.com/passport/", "domain_passport=1");
        cookies.put("https://www.iesdouyin.com/", "odin_tt=2");
        cookies.put("https://www.xiaohongshu.com/", "web_session=must-not-touch");
        List<String> queried = new ArrayList<>();

        List<WebViewCookieCleanupSession.Entry> entries = DouyinCookieProvider.buildEntries(url -> {
            queried.add(url);
            return cookies.get(url);
        });

        assertFalse(entries.isEmpty());
        for (String url : queried) {
            assertFalse("不得读取小红书域名 Cookie: " + url, url.contains("xiaohongshu"));
        }
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            assertTrue("只允许抖音域名: " + entry.url,
                    entry.url.matches("^https://([a-z0-9-]+\\.)*(douyin|iesdouyin)\\.com/.*"));
            assertFalse("不得触碰小红书域名", entry.url.contains("xiaohongshu"));
            assertTrue("删除值必须带 Path/Max-Age/Secure: " + entry.value,
                    entry.value.contains("Path=") && entry.value.contains("Max-Age=0")
                            && entry.value.contains("Secure"));
        }

        // 根路径：host-only 在子域生成，Domain Cookie 只在规范域名生成
        assertTrue(hasEntry(entries, "https://www.douyin.com/",
                "sessionid=; Path=/; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://douyin.com/",
                "sessionid=; Path=/; Domain=.douyin.com; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://iesdouyin.com/",
                "sessionid=; Path=/; Domain=.iesdouyin.com; Max-Age=0; Secure"));
        // 子域 host-only
        assertTrue(hasEntry(entries, "https://m.douyin.com/",
                "sessionid=; Path=/; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://m.douyin.com/",
                "odin_tt=; Path=/; Max-Age=0; Secure"));
        // 多个 Cookie 都生成删除条目
        assertTrue(hasEntry(entries, "https://www.douyin.com/",
                "custom_track=; Path=/; Max-Age=0; Secure"));
        // 非根 Path：仅对在该 Path 实际发现且不属于根路径的 Cookie 生成，覆盖 /passport 与 /passport/
        assertTrue(hasEntry(entries, "https://www.douyin.com/passport/",
                "passport_extra=; Path=/passport; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://www.douyin.com/passport/",
                "passport_extra=; Path=/passport/; Max-Age=0; Secure"));
        // Domain Cookie 只在规范域名上按 Path 生成
        assertTrue(hasEntry(entries, "https://douyin.com/passport/",
                "domain_passport=; Path=/passport; Domain=.douyin.com; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://douyin.com/passport/",
                "domain_passport=; Path=/passport/; Domain=.douyin.com; Max-Age=0; Secure"));
        assertFalse("根路径 Cookie 不应在 /passport/ 上重复生成",
                hasEntryStartingWith(entries, "https://www.douyin.com/passport/", "sessionid="));

        Set<String> urls = new HashSet<>();
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            urls.add(entry.url);
        }
        assertTrue(urls.contains("https://passport.douyin.com/"));
        assertTrue(urls.contains("https://sso.douyin.com/"));
        assertTrue(urls.contains("https://v.douyin.com/"));
        assertTrue(urls.contains("https://www.iesdouyin.com/"));
    }

    @Test
    public void snapshotFailureStillCleansKnownNamesWithoutThrowing() {
        List<WebViewCookieCleanupSession.Entry> entries = DouyinCookieProvider.buildEntries(url -> {
            throw new IllegalStateException("cookie store unavailable");
        });
        assertTrue(hasEntry(entries, "https://www.douyin.com/",
                "sessionid=; Path=/; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://douyin.com/",
                "ttwid=; Path=/; Domain=.douyin.com; Max-Age=0; Secure"));
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            assertTrue("Path 之外的异常文本不得生成空名条目: " + entry.value,
                    !entry.value.startsWith("=;") && !entry.value.startsWith(";"));
        }
    }

    @Test
    public void malformedAndBlankCookieNamesAreIgnored() {
        List<WebViewCookieCleanupSession.Entry> entries = DouyinCookieProvider.buildEntries(url ->
                "https://www.douyin.com/".equals(url)
                        ? " sessionid =abc; ; bad; =x; odin_tt=1; " : null);
        assertTrue(hasEntry(entries, "https://www.douyin.com/",
                "sessionid=; Path=/; Max-Age=0; Secure"));
        assertTrue(hasEntry(entries, "https://www.douyin.com/",
                "odin_tt=; Path=/; Max-Age=0; Secure"));
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            assertFalse("不得生成空 Cookie 名", entry.value.startsWith("=;"));
            assertFalse("不得生成空白 Cookie 名", entry.value.startsWith(" =;"));
        }
    }

    private static boolean hasEntry(List<WebViewCookieCleanupSession.Entry> entries,
                                    String url, String value) {
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            if (entry.url.equals(url) && entry.value.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasEntryStartingWith(List<WebViewCookieCleanupSession.Entry> entries,
                                                String url, String prefix) {
        for (WebViewCookieCleanupSession.Entry entry : entries) {
            if (entry.url.equals(url) && entry.value.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
