package com.douyinparse.app.xhs.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.douyinparse.app.cache.UnifiedParserEngine;
import com.douyinparse.app.core.parser.ParserResult;
import com.douyinparse.app.core.parser.UnifiedParser;
import com.douyinparse.app.core.platform.PlatformDetector;
import com.douyinparse.app.core.platform.PlatformRouteResult;
import com.douyinparse.app.core.platform.PlatformType;
import com.douyinparse.app.xhs.adapter.XhsParserAdapter;
import com.douyinparse.app.xhs.parser.XhsException;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;

/**
 * NET-01 回归：本地假服务器验证响应体硬上限、Cookie 仅发往小红书域、
 * 慢响应超时/取消能中止底层 OkHttp Call 且后续解析不被旧请求阻塞。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class XhsNetworkClientTest {

    private LocalXhsServer server;
    private int port;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> lastCookie = new AtomicReference<>();
    private final CountDownLatch slowStarted = new CountDownLatch(1);
    private final CountDownLatch slowAborted = new CountDownLatch(1);
    private final CountDownLatch slowRelease = new CountDownLatch(1);

    private static final String FAST_HTML = "<html><head></head><body><script>"
            + "window.__INITIAL_STATE__ = {\"note\":{\"noteDetailMap\":{\"65a1\":{\"note\":{"
            + "\"noteId\":\"65a1\",\"title\":\"测试标题\",\"desc\":\"正文 #旅行\","
            + "\"type\":\"normal\",\"user\":{\"userId\":\"u1\",\"nickname\":\"用户甲\","
            + "\"avatar\":\"https://sns-avatar-qc.xhscdn.com/avatar.jpg\"},"
            + "\"interactInfo\":{\"likedCount\":\"12\",\"collectedCount\":\"3\","
            + "\"commentCount\":\"1\",\"shareCount\":\"0\"},"
            + "\"tagList\":[{\"name\":\"旅行\"}],"
            + "\"imageList\":[{\"urlDefault\":"
            + "\"https://sns-img-bd.xhscdn.com/1040g2sg31abc\"}]}}}}}"
            + "</script></body></html>";

    @Before
    public void setUp() throws Exception {
        server = new LocalXhsServer();
        port = server.port;
    }

    @After
    public void tearDown() throws Exception {
        slowRelease.countDown();
        if (server != null) {
            server.close();
        }
    }

    private void route(String path, Map<String, String> headers, OutputStream out)
            throws IOException {
        if ("/explore/65a1".equals(path)) {
            requests.incrementAndGet();
            lastCookie.set(headers.get("cookie"));
            byte[] body = FAST_HTML.getBytes(StandardCharsets.UTF_8);
            writeFixedHead(out, 200, "text/html; charset=utf-8", body.length, null);
            out.write(body);
            out.flush();
        } else if ("/explore/redir".equals(path)) {
            requests.incrementAndGet();
            lastCookie.set(headers.get("cookie"));
            writeFixedHead(out, 302, "text/html", 0,
                    "https://www.xiaohongshu.com/explore/65a1");
        } else if ("/explore/redir-evil".equals(path)) {
            requests.incrementAndGet();
            lastCookie.set(headers.get("cookie"));
            writeFixedHead(out, 302, "text/html", 0, "https://evil.example.com/steal");
        } else if ("/explore/big-length".equals(path)) {
            requests.incrementAndGet();
            writeFixedHead(out, 200, "text/html; charset=utf-8", 1025, null);
            try {
                out.write("0123456789".getBytes(StandardCharsets.UTF_8));
                out.flush();
                Thread.sleep(50);
            } catch (IOException | InterruptedException ignored) {
            }
        } else if ("/explore/big-chunked".equals(path)) {
            requests.incrementAndGet();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                    + "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            try {
                byte[] chunk = new byte[256];
                for (int i = 0; i < 8; i++) {
                    out.write("100\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.write(chunk);
                    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        } else if ("/explore/big-403".equals(path)) {
            requests.incrementAndGet();
            writeFixedHead(out, 403, "text/html; charset=utf-8", 2048, null);
        } else if ("/explore/big-declared".equals(path)) {
            requests.incrementAndGet();
            writeFixedHead(out, 200, "text/html; charset=utf-8",
                    (int) XhsNetworkClient.MAX_BODY_BYTES + 1, null);
        } else if ("/explore/slow".equals(path)) {
            requests.incrementAndGet();
            lastCookie.set(headers.get("cookie"));
            writeFixedHead(out, 200, "text/html; charset=utf-8", 1_000_000, null);
            slowStarted.countDown();
            byte[] chunk = new byte[8192];
            try {
                for (int i = 0; i < 200 && slowRelease.getCount() > 0; i++) {
                    out.write(chunk);
                    out.flush();
                    Thread.sleep(40);
                }
            } catch (IOException e) {
                slowAborted.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            writeFixedHead(out, 404, "text/plain", 0, null);
        }
    }

    private static void writeFixedHead(OutputStream out, int code, String contentType,
                                       long length, String location) throws IOException {
        String reason = code == 200 ? "OK" : code == 302 ? "Found" : code == 403 ? "Forbidden" : "Not Found";
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(' ')
                .append(reason).append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(length).append("\r\n")
                .append("Connection: close\r\n");
        if (location != null) {
            head.append("Location: ").append(location).append("\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private OkHttpClient testClient(int readTimeoutSeconds) {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(2, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    HttpUrl local = request.url().newBuilder()
                            .scheme("http")
                            .host("127.0.0.1")
                            .port(port)
                            .build();
                    return chain.proceed(request.newBuilder().url(local).build());
                })
                .build();
    }

    @Test
    public void followsRedirectAndSendsCookieOnlyToXhsHosts() throws Exception {
        XhsNetworkClient client = new XhsNetworkClient(testClient(3), 1024L);
        XhsPage page = client.fetch("https://www.xiaohongshu.com/explore/redir",
                "web_session=xhs-cookie-secret");
        assertEquals(200, page.httpCode);
        assertTrue(page.html.contains("测试标题"));
        assertEquals("https://www.xiaohongshu.com/explore/65a1", page.finalUrl);
        assertEquals("web_session=xhs-cookie-secret", lastCookie.get());
        assertEquals(2, requests.get());

        // 重定向到非小红书域：在发起该目标请求之前直接拒绝，Cookie 不会发送给外部主机。
        int before = requests.get();
        try {
            client.fetch("https://www.xiaohongshu.com/explore/redir-evil",
                    "web_session=xhs-cookie-secret");
            fail("跨域重定向必须被拒绝");
        } catch (XhsException e) {
            assertEquals("XHS_UNTRUSTED_HOST", e.code);
        }
        assertEquals("不得向 evil 主机发出请求", before + 1, requests.get());

        // 非小红书入口 URL 直接拒绝，不发出任何网络请求。
        try {
            client.fetch("https://evil.example.com/explore/65a1", "web_session=secret");
            fail("非小红书 Host 必须拒绝");
        } catch (XhsException e) {
            assertEquals("XHS_UNTRUSTED_HOST", e.code);
        }
        assertEquals(before + 1, requests.get());
    }

    @Test
    public void rejectsOversizedSuccessAndErrorBodiesByLengthAndStream() throws Exception {
        assertEquals(4L * 1024L * 1024L, XhsNetworkClient.MAX_BODY_BYTES);
        XhsNetworkClient client = new XhsNetworkClient(testClient(3), 1024L);

        assertTooLarge(client, "https://www.xiaohongshu.com/explore/big-length");
        assertTooLarge(client, "https://www.xiaohongshu.com/explore/big-chunked");
        assertTooLarge(client, "https://www.xiaohongshu.com/explore/big-403");

        // 生产 4MiB 上限：只声明超大 Content-Length、不发送正文也必须立即拒绝。
        XhsNetworkClient productionBound = new XhsNetworkClient(testClient(3),
                XhsNetworkClient.MAX_BODY_BYTES);
        assertTooLarge(productionBound, "https://www.xiaohongshu.com/explore/big-declared");

        // 正常页面仍应在上限内成功解析（确认上限不是 0 或误伤正常响应）。
        XhsPage normal = client.fetch("https://www.xiaohongshu.com/explore/65a1",
                "web_session=test");
        assertEquals(200, normal.httpCode);
        assertTrue(normal.html.contains("测试标题"));
    }

    private static void assertTooLarge(XhsNetworkClient client, String url) throws Exception {
        try {
            client.fetch(url, "web_session=test");
            fail("超大响应必须返回明确错误: " + url);
        } catch (XhsException e) {
            assertEquals("XHS_RESPONSE_TOO_LARGE", e.code);
            assertEquals("RESPONSE_TOO_LARGE", e.category);
        }
    }

    @Test
    public void timeoutCancelsUnderlyingOkHttpCallAndNextParseIsNotBlocked() throws Exception {
        XhsNetworkClient network = new XhsNetworkClient(testClient(5), 1024L * 1024L);
        XhsParserAdapter adapter = new XhsParserAdapter(network, () -> "web_session=test");
        UnifiedParserEngine engine = new UnifiedParserEngine(new UnifiedParser(adapter));
        PlatformRouteResult slowRoute = PlatformDetector.detectDirect(
                "https://www.xiaohongshu.com/explore/slow");
        long start = System.currentTimeMillis();
        ParserResult timeoutResult = engine.parseBlocking(slowRoute, 250L, null);
        long elapsed = System.currentTimeMillis() - start;
        assertFalse(timeoutResult.success);
        assertEquals("PARSE_TIMEOUT", timeoutResult.errorCode);
        assertTrue("外层超时应快速返回而不是等待 readTimeout", elapsed < 2000L);
        assertTrue("慢响应已开始", slowStarted.await(1, TimeUnit.SECONDS));
        assertTrue("超时必须真正 cancel 底层 OkHttp Call，释放连接与线程",
                slowAborted.await(2, TimeUnit.SECONDS));

        // 旧慢请求被取消后，立即发起的新请求必须马上得到处理且不被单线程队列阻塞。
        PlatformRouteResult fastRoute = PlatformDetector.detectDirect(
                "https://www.xiaohongshu.com/explore/65a1");
        ParserResult fastResult = engine.parseBlocking(fastRoute, 3000L, null);
        assertTrue("取消后新解析应成功，实际: " + fastResult.errorCode + " "
                + fastResult.errorMessage, fastResult.success);
        assertEquals(PlatformType.XHS, fastResult.platformType);
        assertNotNull(fastResult.data);
        assertNotNull(fastResult.data.xhsData);
        assertEquals("65a1", fastResult.data.xhsData.workId);
    }

    @Test
    public void newParseCancelsPreviousSlowCallImmediately() throws Exception {
        XhsNetworkClient network = new XhsNetworkClient(testClient(5), 1024L * 1024L);
        XhsParserAdapter adapter = new XhsParserAdapter(network, () -> "web_session=test");
        final AtomicReference<ParserResult> slowCallback = new AtomicReference<>();
        final AtomicReference<ParserResult> fastCallback = new AtomicReference<>();
        final CountDownLatch fastDone = new CountDownLatch(1);
        adapter.parse("https://www.xiaohongshu.com/explore/slow", slowCallback::set);
        assertTrue(slowStarted.await(1, TimeUnit.SECONDS));
        long start = System.currentTimeMillis();
        adapter.parse("https://www.xiaohongshu.com/explore/65a1", result -> {
            fastCallback.set(result);
            fastDone.countDown();
        });
        assertTrue("新解析应迅速完成，不被旧慢请求占住单线程队列",
                fastDone.await(2, TimeUnit.SECONDS));
        long elapsed = System.currentTimeMillis() - start;
        assertTrue("新解析耗时应远小于旧请求 readTimeout，实际=" + elapsed, elapsed < 2000L);
        assertNotNull(fastCallback.get());
        assertTrue(fastCallback.get().success);
        assertTrue("旧 OkHttp Call 应被取消", slowAborted.await(2, TimeUnit.SECONDS));
        assertNull("旧请求取消后不得回调", slowCallback.get());
    }

    private final class LocalXhsServer implements Closeable {
        final ServerSocket serverSocket;
        final int port;
        final ExecutorService workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "xhs-test-server");
            t.setDaemon(true);
            return t;
        });
        volatile boolean running = true;

        LocalXhsServer() throws IOException {
            serverSocket = new ServerSocket();
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            port = serverSocket.getLocalPort();
            Thread accept = new Thread(() -> {
                while (running) {
                    try {
                        Socket socket = serverSocket.accept();
                        workers.execute(() -> serve(socket));
                    } catch (IOException e) {
                        if (!running) {
                            return;
                        }
                    }
                }
            }, "xhs-test-accept");
            accept.setDaemon(true);
            accept.start();
        }

        private void serve(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(3000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        s.getInputStream(), StandardCharsets.US_ASCII));
                String requestLine = reader.readLine();
                if (requestLine == null) {
                    return;
                }
                String[] parts = requestLine.split(" ");
                String rawPath = parts.length > 1 ? parts[1] : "/";
                int query = rawPath.indexOf('?');
                String path = query >= 0 ? rawPath.substring(0, query) : rawPath;
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                                line.substring(colon + 1).trim());
                    }
                }
                route(path, headers, s.getOutputStream());
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            running = false;
            serverSocket.close();
            workers.shutdownNow();
        }
    }
}