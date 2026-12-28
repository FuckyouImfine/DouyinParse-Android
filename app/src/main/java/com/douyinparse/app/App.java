package com.douyinparse.app;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

import com.douyinparse.app.cache.ParseRepository;
import com.douyinparse.app.cache.UnifiedParserEngine;
import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.cookie.KuaishouCookieProvider;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.douyin.adapter.DouyinParserAdapter;
import com.douyinparse.app.kuaishou.adapter.KuaishouParserAdapter;
import com.douyinparse.app.kuaishou.network.KuaishouBoundedDns;
import com.douyinparse.app.kuaishou.network.KuaishouHopFetcher;
import com.douyinparse.app.kuaishou.network.KuaishouNetworkClient;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.network.XhsNetworkClient;
import com.douyinparse.app.util.Prefs;

public class App extends Application {

    private static App instance;
    private final DouyinApi api = new DouyinApi();
    // 快手短链重定向与页面请求共享同一有界 DNS worker/队列与请求 deadline。
    private final KuaishouBoundedDns kuaishouDns = new KuaishouBoundedDns();
    private final PlatformRedirectResolver.HopFetcher hopFetcher =
            new KuaishouHopFetcher(new PlatformRedirectResolver.OkHttpHopFetcher(),
                    kuaishouDns);
    private final KuaishouNetworkClient kuaishouNetworkClient =
            new KuaishouNetworkClient(kuaishouDns);
    private final UnifiedParser unifiedParser = new UnifiedParser(
            hopFetcher,
            new DouyinParserAdapter(api),
            new XhsParserAdapter(this, new XhsNetworkClient(), new XhsCookieProvider()),
            new KuaishouParserAdapter(this, kuaishouNetworkClient, new KuaishouCookieProvider()));
    private ParseRepository parseRepository;

    public static DouyinApi api() {
        return instance.api;
    }

    public static boolean instanceAvailable() {
        return instance != null;
    }

    public static UnifiedParser parser() {
        return instance.unifiedParser;
    }

    /** 统一解析缓存仓库：抖音/小红书共用缓存框架，平台数据隔离。 */
    public static ParseRepository cacheRepository() {
        return instance == null ? null : instance.parseRepository;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // 全局仅浅色主题：不受系统深色模式影响。
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
        instance = this;
        api.setCookie(Prefs.getCookie(this));
        parseRepository = new ParseRepository(this,
                new UnifiedParserEngine(unifiedParser, hopFetcher));
        parseRepository.purgeHardExpired();
    }
}