package com.douyinparse.app.xhs.network;

import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.xhs.parser.XhsException;

import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class XhsHttpClassificationTest {

    @Test
    public void generic403IsNotBlanketCookieExpiredOrRiskControl() {
        XhsException e = XhsNetworkClient.classify403(
                "<html><body>Forbidden</body></html>", null, null);
        assertEquals("XHS_HTTP_ERROR", e.code);
        assertEquals("HTTP_FORBIDDEN", e.category);
        assertEquals(403, e.httpStatus);
        assertFalse(e.cookieInvalid);
        assertFalse(e.rateLimited);
    }

    @Test
    public void explicitLoginSignalsClassifyAsCookieInvalid() {
        XhsException body = XhsNetworkClient.classify403(
                "<html><body>请先登录后查看</body></html>", null, null);
        assertEquals("XHS_COOKIE_EXPIRED", body.code);
        assertEquals("COOKIE_INVALID", body.category);
        assertTrue(body.cookieInvalid);

        XhsException location = XhsNetworkClient.classify403(
                "<html></html>", "https://www.xiaohongshu.com/website-login/error", null);
        assertEquals("XHS_COOKIE_EXPIRED", location.code);
        assertTrue(location.cookieInvalid);
    }

    @Test
    public void securityChallengeSignalsClassifyAsAccessRestrictedWithoutAutoRetry() {
        XhsException e = XhsNetworkClient.classify403(
                "<html><body>请完成安全验证 captcha</body></html>", null, null);
        assertEquals("XHS_ACCESS_RESTRICTED", e.code);
        assertEquals("ACCESS_RESTRICTED", e.category);
        assertFalse(e.cookieInvalid);
        assertFalse(e.rateLimited);
    }

    @Test
    public void rateLimitSignalsAndRetryAfterClassifyAsRateLimited() {
        XhsException header = XhsNetworkClient.classify403(
                "<html>Forbidden</html>", null, "120");
        assertEquals("XHS_RATE_LIMITED", header.code);
        assertTrue(header.rateLimited);
        assertEquals("120", header.retryAfter);

        XhsException body = XhsNetworkClient.classify403(
                "<html>操作频繁，请稍后再试</html>", null, null);
        assertEquals("XHS_RATE_LIMITED", body.code);
        assertTrue(body.rateLimited);
    }

    @Test
    public void retryAfterParsesSecondsAndHttpDate() throws Exception {
        assertEquals(120000L, ParserResult.parseRetryAfterMillis("120", 1000L));
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        long target = format.parse("Wed, 21 Oct 2026 07:28:00 GMT").getTime();
        assertEquals(30000L, ParserResult.parseRetryAfterMillis(
                "Wed, 21 Oct 2026 07:28:00 GMT", target - 30000L));
        assertEquals(0L, ParserResult.parseRetryAfterMillis("garbage", 1000L));
        assertEquals(0L, ParserResult.parseRetryAfterMillis("", 1000L));
    }
}