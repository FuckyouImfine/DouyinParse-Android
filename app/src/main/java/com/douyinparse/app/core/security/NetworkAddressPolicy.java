package com.douyinparse.app.core.security;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

import okhttp3.Dns;

/**
 * 公网地址策略与 OkHttp 安全 DNS：
 * - 解析结果中只要出现回环、私网、链路本地、组播、未指定、CGNAT、文档/保留地址，立即拒绝；
 * - OkHttp 实际连接使用本次 lookup 返回的已校验地址，避免“先校验、再解析”的 DNS rebinding 窗口；
 * - 每次连接/每次重定向都会重新 lookup 并重新校验。
 */
public final class NetworkAddressPolicy {

    private NetworkAddressPolicy() {
    }

    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** 自定义 DNS 解析器，供测试注入模拟 DNS rebinding。 */
    public static final class SafeDns implements Dns {
        private final Resolver resolver;

        public SafeDns() {
            this(InetAddress::getAllByName);
        }

        public SafeDns(Resolver resolver) {
            this.resolver = resolver == null ? InetAddress::getAllByName : resolver;
        }

        @Override
        public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            InetAddress[] addresses = resolver.resolve(hostname);
            requirePublic(hostname, addresses);
            return Arrays.asList(addresses);
        }
    }

    public static void requirePublic(String host, InetAddress[] addresses)
            throws UnknownHostException {
        if (addresses == null || addresses.length == 0) {
            throw new UnknownHostException("域名无解析结果: " + host);
        }
        for (InetAddress address : addresses) {
            if (address == null || !isPublicAddress(address)) {
                String literal = address == null ? "null" : address.getHostAddress();
                throw new UnknownHostException("拒绝非公网地址: " + host + " -> " + literal);
            }
        }
    }

    public static boolean isPublicAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] raw = address.getAddress();
        if (address instanceof Inet4Address && raw.length == 4) {
            return isPublicIpv4(raw);
        }
        if (address instanceof Inet6Address && raw.length == 16) {
            byte[] mapped = ipv4Mapped(raw);
            if (mapped != null) {
                return isPublicIpv4(mapped);
            }
            return isPublicIpv6(raw);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] b) {
        int a0 = b[0] & 0xff;
        int a1 = b[1] & 0xff;
        int a2 = b[2] & 0xff;
        if (a0 == 0 || a0 == 10 || a0 == 127) {
            return false;
        }
        if (a0 == 100 && a1 >= 64 && a1 <= 127) {
            return false; // 100.64.0.0/10 CGNAT
        }
        if (a0 == 169 && a1 == 254) {
            return false; // link-local
        }
        if (a0 == 172 && a1 >= 16 && a1 <= 31) {
            return false;
        }
        if (a0 == 192 && a1 == 168) {
            return false;
        }
        if (a0 == 192 && a1 == 0 && (a2 == 0 || a2 == 2)) {
            return false;
        }
        if (a0 == 198 && (a1 == 18 || a1 == 19)) {
            return false;
        }
        if (a0 == 198 && a1 == 51 && a2 == 100) {
            return false;
        }
        if (a0 == 203 && a1 == 0 && a2 == 113) {
            return false;
        }
        // 224.0.0.0/4 组播 + 240.0.0.0/4 保留 + 广播
        return a0 < 224;
    }

    private static boolean isPublicIpv6(byte[] b) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        // ::/128, ::1/128 已由 InetAddress 判断，这里再显式兜底
        boolean allZeroPrefix = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                allZeroPrefix = false;
                break;
            }
        }
        if (allZeroPrefix && b[10] == 0 && b[11] == 0) {
            return false;
        }
        if ((first & 0xfe) == 0xfc) {
            return false; // fc00::/7 unique local
        }
        if (first == 0xfe && (second & 0xc0) == 0x80) {
            return false; // fe80::/10 link-local
        }
        if (first == 0xfe && (second & 0xc0) == 0xc0) {
            return false; // fec0::/10 site-local
        }
        if (first == 0xff) {
            return false; // multicast
        }
        // 2001:db8::/32 documentation
        if (first == 0x20 && second == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) {
            return false;
        }
        return true;
    }

    private static byte[] ipv4Mapped(byte[] b) {
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                return null;
            }
        }
        if ((b[10] & 0xff) != 0xff || (b[11] & 0xff) != 0xff) {
            return null;
        }
        return new byte[]{b[12], b[13], b[14], b[15]};
    }
}