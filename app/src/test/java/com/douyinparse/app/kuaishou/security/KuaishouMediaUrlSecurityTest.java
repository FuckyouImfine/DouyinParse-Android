package com.douyinparse.app.kuaishou.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPolicySnapshot;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaPurpose;
import com.douyinparse.app.kuaishou.security.KuaishouHostPolicy.MediaUrlStatus;

import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** T08-T12、T18、T22：媒体 Host 安全边界与不可变策略快照测试。 */
public class KuaishouMediaUrlSecurityTest {

    private static final String VIDEO_HOST = "v1.kwaicdn.com";
    private static final String IMAGE_HOST = "p2.a.yximgs.com";

    @Test
    public void t08ToT10ExactHostAllowedAndUnknownSimilarSiblingPageHostsRejected() {
        assertTrusted("https://v1.kwaicdn.com/ksc2/a.mp4", MediaPurpose.VIDEO);
        assertTrusted("https://V1.KWAICDN.COM/ksc2/a.mp4", MediaPurpose.VIDEO);
        assertTrusted("https://p2.a.yximgs.com/upic/a.jpg", MediaPurpose.IMAGE);
        assertTrusted("https://p23.a.yximgs.com/upic/a.jpg", MediaPurpose.COVER);

        // T08 未知 Host
        assertUntrusted("https://unknown.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://p5.a.yximgs.com/a.jpg", MediaPurpose.IMAGE);
        // T09 相似域名
        assertUntrusted("https://v1.kwaicdn.com.evil.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://evil-v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://p2.a.yximgs.com.evil.com/a.jpg", MediaPurpose.IMAGE);
        // T10 兄弟子域 / 父域 / 页面 Host
        assertUntrusted("https://v2.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://a.v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://www.kuaishou.com/a.mp4", MediaPurpose.VIDEO);
        assertUntrusted("https://v.m.chenzhongtech.com/a.jpg", MediaPurpose.IMAGE);
        // 用途隔离：视频 Host 不得当图片/封面，图片 Host 不得当视频
        assertUntrusted("https://v1.kwaicdn.com/a.jpg", MediaPurpose.IMAGE);
        assertUntrusted("https://v1.kwaicdn.com/a.jpg", MediaPurpose.COVER);
        assertUntrusted("https://p2.a.yximgs.com/a.mp4", MediaPurpose.VIDEO);
    }

    @Test
    public void t11InvalidPortAndSchemeUserInfoRejected() {
        assertInvalid("https://v1.kwaicdn.com:8443/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("http://v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("ftp://v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://user@v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://user:pass@v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com@evil.com/a.mp4", MediaPurpose.VIDEO);
        // 默认端口显式写法属于默认端口，仍可接受
        assertTrusted("https://v1.kwaicdn.com:443/a.mp4", MediaPurpose.VIDEO);
    }

    @Test
    public void t12TrailingDotIdnIpAndMalformedHostsRejected() {
        assertInvalid("https://v1.kwaicdn.com./a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://p2.a.yximgs.com./a.jpg", MediaPurpose.IMAGE);
        assertInvalid("https://.v1.kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1..kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        // 相似 Unicode / 全角点 IDN 不得被规范化后误判为可信
        assertNotTrusted("https://v1。kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertNotTrusted("https://v1．kwaicdn.com/a.mp4", MediaPurpose.VIDEO);
        assertNotTrusted("https://v1.kwaıcdn.com/a.mp4", MediaPurpose.VIDEO);
        // IP 字面量
        assertNotTrusted("https://127.0.0.1/a.mp4", MediaPurpose.VIDEO);
        assertNotTrusted("https://[::1]/a.mp4", MediaPurpose.VIDEO);
        assertNotTrusted("https://2130706433/a.mp4", MediaPurpose.VIDEO);
        // 非法/空 host
        assertInvalid("https:///a.mp4", MediaPurpose.VIDEO);
        assertInvalid("https:///", MediaPurpose.VIDEO);
        assertInvalid("not a url", MediaPurpose.VIDEO);
        assertInvalid("", MediaPurpose.VIDEO);
        assertInvalid(null, MediaPurpose.VIDEO);
    }

    @Test
    public void t13MalformedPathAndEncodedTraversalRejectedBySharedPolicy() {
        assertInvalid("https://v1.kwaicdn.com/upic/%2e%2e/secret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic/%2E%2E/secret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic/../secret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic/%2fsecret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic/%5csecret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic//secret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/upic\\secret.mp4", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/", MediaPurpose.VIDEO);
        assertInvalid("https://v1.kwaicdn.com/a.mp4#fragment", MediaPurpose.VIDEO);
        // 正常路径仍允许
        assertTrusted("https://v1.kwaicdn.com/ksc2/path/a-b_1.mp4?tt=1", MediaPurpose.VIDEO);
    }

    @Test
    public void t14SnapshotIsImmutableAndPreservesPurposeSeparation() {
        Set<String> input = new HashSet<>(Collections.singletonList(VIDEO_HOST));
        MediaPolicySnapshot snapshot = new MediaPolicySnapshot(
                input, Collections.<String>emptySet(), Collections.<String>emptySet());
        input.add(IMAGE_HOST);
        assertFalse("构造快照必须拷贝输入集合", snapshot.isTrusted(MediaPurpose.IMAGE, IMAGE_HOST));
        assertTrue(snapshot.isTrusted(MediaPurpose.VIDEO, VIDEO_HOST));
        try {
            snapshot.hostsFor(MediaPurpose.VIDEO).add("evil.example");
            fail("策略快照集合必须不可变");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
        // 生产快照为不可变快照，解析/缓存/下载读取同一实例
        MediaPolicySnapshot production = KuaishouHostPolicy.productionMediaPolicy();
        assertTrue(production == KuaishouHostPolicy.PRODUCTION_MEDIA_POLICY);
        assertFalse(production.isTrusted(MediaPurpose.VIDEO, "p2.a.yximgs.com"));
        assertTrue(production.isTrusted(MediaPurpose.IMAGE, "p2.a.yximgs.com"));
    }

    @Test
    public void t15PolicyChangeRevalidatesUrlAgainstNewSnapshot() {
        String oldHost = "old.cdn.example";
        String url = "https://" + oldHost + "/video.mp4";
        MediaPolicySnapshot oldPolicy = new MediaPolicySnapshot(
                Collections.singleton(oldHost), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        MediaPolicySnapshot newPolicy = new MediaPolicySnapshot(
                Collections.singleton(VIDEO_HOST), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        assertEquals(MediaUrlStatus.TRUSTED,
                KuaishouHostPolicy.checkMediaUrl(url, MediaPurpose.VIDEO, oldPolicy).status);
        assertEquals(MediaUrlStatus.UNTRUSTED,
                KuaishouHostPolicy.checkMediaUrl(url, MediaPurpose.VIDEO, newPolicy).status);
        assertEquals(MediaUrlStatus.UNTRUSTED,
                KuaishouHostPolicy.checkMediaUrl(url, MediaPurpose.VIDEO,
                        KuaishouHostPolicy.productionMediaPolicy()).status);
    }

    @Test
    public void t22ConcurrentSnapshotReadsStayConsistentDuringAtomicReferenceSwap() throws Exception {
        MediaPolicySnapshot policyA = new MediaPolicySnapshot(
                Collections.singleton("v1.kwaicdn.com"), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        MediaPolicySnapshot policyB = new MediaPolicySnapshot(
                Collections.singleton("v23-3.kwaicdn.com"), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        AtomicReference<MediaPolicySnapshot> current = new AtomicReference<>(policyA);
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicBoolean inconsistent = new AtomicBoolean(false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch started = new CountDownLatch(1);
        Future<?> worker = pool.submit(() -> {
            started.countDown();
            while (!stop.get()) {
                MediaPolicySnapshot snapshot = current.get();
                boolean a = snapshot.isTrusted(MediaPurpose.VIDEO, "v1.kwaicdn.com");
                boolean b = snapshot.isTrusted(MediaPurpose.VIDEO, "v23-3.kwaicdn.com");
                // 同一快照内只应命中一个 Host，不能出现同时命中两个的“半更新”状态。
                if (a == b) {
                    inconsistent.set(true);
                    break;
                }
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        for (int i = 0; i < 1000; i++) {
            current.set(i % 2 == 0 ? policyB : policyA);
        }
        stop.set(true);
        worker.get(5, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertFalse("读取完整不可变快照时不得出现半更新状态", inconsistent.get());
    }

    private static void assertTrusted(String url, MediaPurpose purpose) {
        assertEquals(url, MediaUrlStatus.TRUSTED,
                KuaishouHostPolicy.checkMediaUrl(url, purpose).status);
    }

    private static void assertUntrusted(String url, MediaPurpose purpose) {
        assertEquals(url, MediaUrlStatus.UNTRUSTED,
                KuaishouHostPolicy.checkMediaUrl(url, purpose).status);
    }

    private static void assertInvalid(String url, MediaPurpose purpose) {
        assertEquals(url, MediaUrlStatus.INVALID,
                KuaishouHostPolicy.checkMediaUrl(url, purpose).status);
    }

    private static void assertNotTrusted(String url, MediaPurpose purpose) {
        assertFalse(url, KuaishouHostPolicy.checkMediaUrl(url, purpose).isTrusted());
    }
}