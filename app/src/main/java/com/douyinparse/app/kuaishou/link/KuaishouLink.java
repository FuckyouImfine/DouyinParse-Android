package com.douyinparse.app.kuaishou.link;

import com.douyinparse.app.core.platform.PlatformRouteResult;

/**
 * 快手链接身份结果（纯本地，无网络）。字段不包含原始 query 中的未知 token。
 */
public final class KuaishouLink {

    public enum Type {
        SHORT_V_CODE,
        SHORT_F_CODE,
        PC_VIDEO,
        WEB_PHOTO,
        APP_PHOTO
    }

    public final Type type;
    public final String workId;
    public final String authorId;
    public final String shareCode;
    public final String normalizedUrl;
    public final String canonicalUrl;

    KuaishouLink(Type type, String workId, String authorId, String shareCode,
                 String normalizedUrl, String canonicalUrl) {
        this.type = type;
        this.workId = workId == null ? "" : workId;
        this.authorId = authorId == null ? "" : authorId;
        this.shareCode = shareCode == null ? "" : shareCode;
        this.normalizedUrl = normalizedUrl == null ? "" : normalizedUrl;
        this.canonicalUrl = canonicalUrl == null ? "" : canonicalUrl;
    }

    public boolean isShortLink() {
        return type == Type.SHORT_V_CODE || type == Type.SHORT_F_CODE;
    }

    public boolean isDetailLink() {
        return type == Type.PC_VIDEO || type == Type.WEB_PHOTO || type == Type.APP_PHOTO;
    }

    public boolean isAppSharePage() {
        return type == Type.APP_PHOTO;
    }

    public boolean hasWorkId() {
        return !workId.isEmpty();
    }

    public static final class Result {
        public final KuaishouLink link;
        public final PlatformRouteResult.Error error;
        public final String message;

        private Result(KuaishouLink link, PlatformRouteResult.Error error, String message) {
            this.link = link;
            this.error = error == null ? PlatformRouteResult.Error.OK : error;
            this.message = message == null ? "" : message;
        }

        public static Result ok(KuaishouLink link) {
            return new Result(link, PlatformRouteResult.Error.OK, "");
        }

        public static Result fail(PlatformRouteResult.Error error, String message) {
            return new Result(null, error, message);
        }

        public boolean isSuccess() {
            return error == PlatformRouteResult.Error.OK && link != null;
        }
    }
}