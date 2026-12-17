package com.douyinparse.app;

import android.app.Application;

import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.core.cookie.XhsCookieProvider;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.douyin.adapter.DouyinParserAdapter;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.network.XhsNetworkClient;
import com.douyinparse.app.util.Prefs;

public class App extends Application {

    private static App instance;
    private final DouyinApi api = new DouyinApi();
    private final UnifiedParser unifiedParser = new UnifiedParser(
            new DouyinParserAdapter(api),
            new XhsParserAdapter(this, new XhsNetworkClient(), new XhsCookieProvider()));

    public static DouyinApi api() {
        return instance.api;
    }

    public static boolean instanceAvailable() {
        return instance != null;
    }

    public static UnifiedParser parser() {
        return instance.unifiedParser;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        api.setCookie(Prefs.getCookie(this));
    }
}