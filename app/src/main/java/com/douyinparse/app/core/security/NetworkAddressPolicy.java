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
        if (a0 == 192 && a1 == 88 && a2 == 99) {
            return false; // 192.88.99.0/24 已废弃的 6to4 中继任播地址
        }
        // 224.0.0.0/4 组播 + 240.0.0.0/4 保留 + 广播
        return a0 < 224;
    }

    private static boolean isPublicIpv6(byte[] b) {
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        int third = b[2] & 0xff;
        int fourth = b[3] & 0xff;
        // ::/128, ::1/128, ::/96（IPv4-compatible）已由 InetAddress 判断，这里再显式兜底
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
        // 64:ff9b::/96（NAT64 well-known）与 64:ff9b:1::/48（本地 NAT64）
        if (first == 0x00 && second == 0x64 && third == 0xff && fourth == 0x9b) {
            return false;
        }
        // 100::/64 仅用于丢弃的保留前缀
        if (first == 0x01 && second == 0x00 && isZeroRange(b, 2, 8)) {
            return false;
        }
        // 2001::/32 Teredo、2001:2::/48 基准测试、2001:10::/28 / 2001:20::/28 ORCHID
        if (first == 0x20 && second == 0x01) {
            if (third == 0x00 && fourth == 0x00) {
                return false; // 2001::/32 Teredo
            }
            if (third == 0x00 && fourth == 0x02 && b[4] == 0 && b[5] == 0) {
                return false; // 2001:2::/48 benchmark
            }
            if (third == 0x00 && (fourth == 0x10 || fourth == 0x20)
                    && (b[4] & 0xf0) == 0) {
                return false; // 2001:10::/28 / 2001:20::/28 ORCHID
            }
        }
        // 2002::/16 6to4（可内嵌 IPv4，含私网/回环）
        if (first == 0x20 && second == 0x02) {
            return false;
        }
        // 3fff::/20 文档地址
        if (first == 0x3f && second == 0xff && (third & 0xf0) == 0) {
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
        if (first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8) {
            return false;
        }
        return true;
    }

    private static boolean isZeroRange(byte[] bytes, int from, int toExclusive) {
        for (int i = from; i < toExclusive; i++) {
            if (bytes[i] != 0) {
                return false;
            }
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