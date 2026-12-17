package com.douyinparse.app.account;

import android.content.Context;

/**
 * 账号/Cookie 业务服务定位器。UI 只通过这里获取业务仓库与检测服务，
 * 不直接访问 SharedPreferences、CookieManager 或网络客户端。
 */
public final class AccountServices {

    private static AccountServices instance;

    private final Context appContext;
    private final PlatformCookieRepository cookieRepository;
    private final AccountStatusRepository accountStatusRepository;
    private final CookieValidationService validationService;
    private final WebLoginCookieBridge webLoginCookieBridge;

    private AccountServices(Context context) {
        this.appContext = context.getApplicationContext();
        this.cookieRepository = new PlatformCookieRepository(appContext);
        this.accountStatusRepository = new AccountStatusRepository(appContext, cookieRepository);
        this.validationService = new CookieValidationService(cookieRepository);
        this.webLoginCookieBridge = new WebLoginCookieBridge(cookieRepository);
    }

    public static synchronized AccountServices get(Context context) {
        if (instance == null || instance.appContext != context.getApplicationContext()) {
            instance = new AccountServices(context);
        }
        return instance;
    }

    /** 测试隔离：清除静态单例，避免不同 Robolectric Application 实例共享状态。 */
    public static synchronized void resetForTest() {
        instance = null;
    }

    public PlatformCookieRepository cookieRepository() {
        return cookieRepository;
    }

    public AccountStatusRepository accountStatusRepository() {
        return accountStatusRepository;
    }

    public CookieValidationService validationService() {
        return validationService;
    }

    public WebLoginCookieBridge webLoginCookieBridge() {
        return webLoginCookieBridge;
    }
}