package com.douyinparse.app.core.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRedirectResolver;
import com.douyinparse.app.core.platform.PlatformRouteResult;

import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Stage 1B：P1-01 地址策略与 DNS 校验回归。 */
public class NetworkAddressPolicyStage1Test {

    @Test
    public void ipv6SpecialRangesAreRejected() throws Exception {
        String[] blocked = {
                "64:ff9b::7f00:1",       // NAT64 内嵌 127.0.0.1
                "64:ff9b:1::1",          // 本地 NAT64
                "100::1",                // 100::/64 discard-only
                "2001::1",               // Teredo
                "2001:2::1",             // benchmark
                "2001:10::1",            // ORCHID
                "2001:20::1",            // ORCHIDv2
                "2002:7f00:1::",         // 6to4 内嵌 127.0.0.1
                "3fff::1",               // 文档地址
                "::127.0.0.1",           // IPv4-compatible
                "::ffff:10.0.0.1"        // IPv4-mapped 私网
        };
        for (String ip : blocked) {
            assertFalse("必须拒绝 IPv6 特殊/内嵌地址 " + ip,
                    NetworkAddressPolicy.isPublicAddress(InetAddress.getByName(ip)));
        }
        assertTrue(NetworkAddressPolicy.isPublicAddress(
                InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946")));
        assertTrue(NetworkAddressPolicy.isPublicAddress(
                InetAddress.getByName("2400:cb00:2048:1::c629:d7a2")));
    }

    @Test
    public void ipv4SpecialAndReservedRangesAreRejected() throws Exception {
        String[] blocked = {
                "192.88.99.1", "198.18.0.1", "198.19.255.254", "192.0.0.1",
                "192.0.2.1", "198.51.100.1", "203.0.113.1", "255.255.255.255"
        };
        for (String ip : blocked) {
            assertFalse("必须拒绝 IPv4 特殊/保留地址 " + ip,
                    NetworkAddressPolicy.isPublicAddress(InetAddress.getByName(ip)));
        }
        assertTrue(NetworkAddressPolicy.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        assertTrue(NetworkAddressPolicy.isPublicAddress(InetAddress.getByName("93.184.216.34")));
    }

    @Test
    public void safeDnsReturnsExactlyTheValidatedAddresses() throws Exception {
        InetAddress publicAddress = InetAddress.getByName("93.184.216.34");
        NetworkAddressPolicy.SafeDns dns = new NetworkAddressPolicy.SafeDns(
                host -> new InetAddress[]{publicAddress});
        List<InetAddress> resolved = dns.lookup("good.example");
        assertEquals(1, resolved.size());
        assertSame("OkHttp 必须连接本次校验通过的那个 InetAddress 实例", publicAddress,
                resolved.get(0));
    }

    @Test
    public void safeDnsRejectsIpLiteralsAndEachLookupIsRevalidated() throws Exception {
        NetworkAddressPolicy.SafeDns system = new NetworkAddressPolicy.SafeDns();
        for (String literal : new String[]{"127.0.0.1", "10.0.0.1", "::1"}) {
            try {
                system.lookup(literal);
                fail("IP 字面量也必须经过公网校验: " + literal);
            } catch (UnknownHostException expected) {
                assertTrue(expected.getMessage().contains("拒绝非公网地址"));
            }
        }

        AtomicInteger calls = new AtomicInteger();
        NetworkAddressPolicy.SafeDns rebinding = new NetworkAddressPolicy.SafeDns(host ->
                calls.getAndIncrement() == 0
                        ? new InetAddress[]{InetAddress.getByName("93.184.216.34")}
                        : new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        assertEquals(1, rebinding.lookup("rebind.example").size());
        try {
            rebinding.lookup("rebind.example");
            fail("第二次解析返回私网地址时必须失败关闭");
        } catch (UnknownHostException expected) {
            assertTrue(expected.getMessage().contains("拒绝非公网地址"));
        }
        assertEquals(2, calls.get());
    }

    @Test
    public void okHttpHopFetcherIsWiredToSafeDnsAndFailsClosed() {
        NetworkAddressPolicy.SafeDns rejectingDns = new NetworkAddressPolicy.SafeDns(
                host -> new InetAddress[]{InetAddress.getByName("127.0.0.1")});
        PlatformRedirectResolver.OkHttpHopFetcher fetcher =
                new PlatformRedirectResolver.OkHttpHopFetcher(rejectingDns);
        try {
            fetcher.fetch("https://v.douyin.com/abc/");
            fail("SafeDns 拒绝私网解析时 OkHttpHopFetcher 必须失败");
        } catch (IOException expected) {
            assertTrue("应来自 SafeDns 的非公网拒绝，实际: " + expected.getMessage(),
                    expected.getMessage() != null && expected.getMessage().contains("拒绝非公网地址"));
        }

        PlatformRouteResult route = PlatformRedirectResolver.resolveIfNeeded(
                PlatformDetector.detect("https://v.douyin.com/abc/"), fetcher);
        assertFalse(route.isSuccess());
        assertEquals(PlatformRouteResult.Error.REDIRECT_HTTP_ERROR, route.error);
    }
}
