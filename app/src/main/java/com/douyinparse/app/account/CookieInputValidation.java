package com.douyinparse.app.account;

/** Cookie 导入校验结果：只向 UI 提供脱敏预览和错误原因，不回传完整 Cookie。 */
public final class CookieInputValidation {
    public final boolean valid;
    public final String errorMessage;
    public final String maskedPreview;
    public final int pairCount;

    private CookieInputValidation(boolean valid, String errorMessage, String maskedPreview, int pairCount) {
        this.valid = valid;
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.maskedPreview = maskedPreview == null ? "" : maskedPreview;
        this.pairCount = pairCount;
    }

    public static CookieInputValidation ok(String maskedPreview, int pairCount) {
        return new CookieInputValidation(true, "", maskedPreview, pairCount);
    }

    public static CookieInputValidation error(String message) {
        return new CookieInputValidation(false, message, "", 0);
    }
}