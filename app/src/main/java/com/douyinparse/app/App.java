package com.douyinparse.app;

import android.app.Application;

import com.douyinparse.app.core.DouyinApi;
import com.douyinparse.app.util.Prefs;

public class App extends Application {

    private static App instance;
    private final DouyinApi api = new DouyinApi();

    public static DouyinApi api() {
        return instance.api;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        api.setCookie(Prefs.getCookie(this));
    }
}