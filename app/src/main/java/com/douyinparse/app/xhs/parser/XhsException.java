package com.douyinparse.app.xhs.parser;

/** 小红书解析/网络错误，带稳定错误码，禁止把失败伪装成成功。 */
public class XhsException extends Exception {

    public final String code;

    public XhsException(String code, String message) {
        super(message);
        this.code = code == null ? "XHS_ERROR" : code;
    }

    public XhsException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code == null ? "XHS_ERROR" : code;
    }
}