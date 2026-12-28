package com.douyinparse.app;

import static org.junit.Assert.assertEquals;

import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.UnifiedUserAgent;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.download.DownloadRedirectPolicy;
import com.douyinparse.app.xhs.network.XhsNetworkClient;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Map;

import okhttp3.Request;

/** 统一 UA：所有网络入口、短链解析、下载中心与桌面 WebView 使用同一 Chrome 159 UA。 */
public class UnifiedUserAgentTest {

    private static final String EXPECTED =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36";

    @Test
    public void unifiedUserAgentConstantMatchesExpectedValue() {
        assertEquals(EXPECTED, UnifiedUserAgent.VALUE);
    }

    @Test
    public void allNetworkEntryPointsUseUnifiedUserAgent() throws Exception {
        assertEquals("抖音 API", EXPECTED, DouyinApi.UA);
        assertEquals("小红书网络客户端", EXPECTED, XhsNetworkClient.UA);
        assertEquals("抖音下载", EXPECTED, DownloadRedirectPolicy.userAgent(PlatformType.DOUYIN));
        assertEquals("小红书下载", EXPECTED, DownloadRedirectPolicy.userAgent(PlatformType.XHS));

        Method xhsBuild = XhsNetworkClient.class.getDeclaredMethod(
                "buildRequest", String.class, String.class);
        xhsBuild.setAccessible(true);
        Request xhsRequest = (Request) xhsBuild.invoke(null,
                "https://www.xiaohongshu.com/explore/1", "web_session=abc");
        assertEquals("小红书请求头", EXPECTED, xhsRequest.header("User-Agent"));

        Class<?> hopClass = Class.forName(
                "com.douyinparse.app.core.platform.PlatformRedirectResolver$OkHttpHopFetcher");
        Method hopBuild = hopClass.getDeclaredMethod("buildRequest", String.class);
        hopBuild.setAccessible(true);
        Request hopRequest = (Request) hopBuild.invoke(null, "https://v.douyin.com/abc/");
        assertEquals("短链逐跳请求头", EXPECTED, hopRequest.header("User-Agent"));

        Method douyinHeaders = DouyinApi.class.getDeclaredMethod(
                "buildHeaders", String.class, String.class);
        douyinHeaders.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> headers = (Map<String, String>) douyinHeaders.invoke(
                new DouyinApi(), "https://www.douyin.com/", "web_session=abc");
        assertEquals("抖音 API 请求头", EXPECTED, headers.get("User-Agent"));
    }
}