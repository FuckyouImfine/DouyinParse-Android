package com.douyinparse.app.kuaishou.security;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 快手 Cookie 域名策略：导入识别域与发送 Host 严格分离。
 *
 * - {@link #COOKIE_ACCEPT_DOMAINS} 仅用于粘贴导入识别、格式校验与清理判断，
 *   允许四个官方根域及其严格边界子域；
 * - {@link #COOKIE_SEND_HOSTS} 仅用于实际附加 Cookie 请求头，只包含两个精确 Host；
 * - 发送判断使用精确集合相等，绝不复用导入识别用的边界子域判断；
 * - 任何网络 Host 白名单/媒体/下载放行均不读取本类。
 */
public final class KuaishouCookiePolicy {

    /** 仅用于导入识别/校验/清理的官方根域。 */
    public static final Set<String> COOKIE_ACCEPT_DOMAINS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "kuaishou.com",
                    "kuaishou.cn",
                    "chenzhongtech.com",
                    "chenzhongtech.cn"
            )));

    /** 实际发送 Cookie 的精确 Host 白名单。 */
    public static final Set<String> COOKIE_SEND_HOSTS = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "www.kuaishou.com",
                    "kuaishou.com"
            )));

    private KuaishouCookiePolicy() {
    }

    /**
     * 仅用于 Cookie 粘贴内容中独立域名 token 的导入识别/清理判断。
     * 该方法不属于网络 Host 白名单，禁止被网络发送或媒体/下载策略复用。
     */
    public static boolean isCookieAcceptDomainToken(String token) {
        String value = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith(".")) {
            value = value.substring(1);
        }
        if (value.isEmpty() || value.endsWith(".") || value.startsWith(".")
                || value.contains("..")) {
            return false;
        }
        for (String root : COOKIE_ACCEPT_DOMAINS) {
            if (value.equals(root) || value.endsWith("." + root)) {
                return true;
            }
        }
        return false;
    }

    /** 实际发送 Cookie 的精确 Host 判断（只做精确相等）。 */
    public static boolean isCookieSendHost(String host) {
        String normalized = KuaishouHostPolicy.normalizeHost(host);
        return !normalized.isEmpty() && COOKIE_SEND_HOSTS.contains(normalized);
    }
}