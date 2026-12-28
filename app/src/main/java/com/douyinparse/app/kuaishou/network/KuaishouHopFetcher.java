package com.douyinparse.app.kuaishou.network;

import androidx.annotation.Nullable;

import com.douyinparse.app.core.network.RequestDeadline;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy;

import java.io.IOException;

import okhttp3.HttpUrl;

/**
 * 路由感知的短链重定向 HopFetcher：
 * - 快手页面精确 Host 使用共享 KuaishouBoundedDns（每跳按同一 deadline 绑定），并禁用隐式连接重试；
 * - 其他平台继续使用原有 SafeDns HopFetcher，不改变抖音/小红书行为。
 */
public final class KuaishouHopFetcher implements PlatformRedirectResolver.HopFetcher {

    private final PlatformRedirectResolver.HopFetcher defaultFetcher;
    private final PlatformRedirectResolver.HopFetcher kuaishouFetcher;

    public KuaishouHopFetcher(PlatformRedirectResolver.HopFetcher defaultFetcher,
                              KuaishouBoundedDns kuaishouDns) {
        if (defaultFetcher == null) {
            throw new IllegalArgumentException("defaultFetcher == null");
        }
        if (kuaishouDns == null) {
            throw new IllegalArgumentException("kuaishouDns == null");
        }
        this.defaultFetcher = defaultFetcher;
        this.kuaishouFetcher = new PlatformRedirectResolver.OkHttpHopFetcher(
                kuaishouDns,
                kuaishouDns::boundTo,
                false);
    }

    private PlatformRedirectResolver.HopFetcher select(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed != null && KuaishouHostPolicy.isPageTrustedHost(parsed.host())) {
            return kuaishouFetcher;
        }
        return defaultFetcher;
    }

    @Nullable
    @Override
    public PlatformRedirectResolver.Hop fetch(String url) throws IOException {
        return select(url).fetch(url);
    }

    @Nullable
    @Override
    public PlatformRedirectResolver.Hop fetch(String url, RequestDeadline deadline)
            throws IOException {
        return select(url).fetch(url, deadline);
    }
}