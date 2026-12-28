package com.douyinparse.app.core.platform;

import java.util.Locale;

/** 统一支持平台。 */
public enum PlatformType {
    DOUYIN("douyin"),
    XHS("xhs"),
    KUAISHOU("kuaishou"),
    UNKNOWN("unknown");

    public final String id;

    PlatformType(String id) {
        this.id = id;
    }

    public static PlatformType fromId(String id) {
        if (id == null) {
            return UNKNOWN;
        }
        String value = id.toLowerCase(Locale.ROOT);
        for (PlatformType type : values()) {
            if (type.id.equals(value)) {
                return type;
            }
        }
        return UNKNOWN;
    }
}