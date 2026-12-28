package com.douyinparse.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import android.content.Context;

import com.douyinparse.app.core.cookie.DouyinCookieProvider;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.platform.PlatformType;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CookieIsolationTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        new DouyinCookieProvider().clearCookie(context);
        new XhsCookieProvider().clearCookie(context);
    }

    @Test
    public void storesCookiesIndependentlyAndClearsOnlyOnePlatform() {
        DouyinCookieProvider douyin = new DouyinCookieProvider();
        XhsCookieProvider xhs = new XhsCookieProvider();
        assertEquals(PlatformType.DOUYIN, douyin.platform());
        assertEquals(PlatformType.XHS, xhs.platform());

        douyin.saveCookie(context, "sessionid=douyin-secret");
        xhs.saveCookie(context, "web_session=xhs-secret");
        assertEquals("sessionid=douyin-secret", douyin.getCookie(context));
        assertEquals("web_session=xhs-secret", xhs.getCookie(context));
        assertNotEquals(douyin.getCookie(context), xhs.getCookie(context));

        douyin.clearCookie(context);
        assertEquals("", douyin.getCookie(context));
        assertEquals("小红书登录态不得被抖音清理", "web_session=xhs-secret",
                xhs.getCookie(context));

        douyin.saveCookie(context, "sessionid=douyin-new");
        xhs.clearCookie(context);
        assertEquals("", xhs.getCookie(context));
        assertEquals("抖音登录态不得被小红书清理", "sessionid=douyin-new",
                douyin.getCookie(context));
    }
}