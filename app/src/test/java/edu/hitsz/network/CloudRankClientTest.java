package edu.hitsz.network;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.score.ScoreRecord;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Android 端 CloudRankClient（OkHttp + Gson）与 ServerConfig 单元测试，
 * 使用基于原生 ServerSocket 的微型 HTTP/1.1 桩服务端闭环验证全流程。
 */
public class CloudRankClientTest {
    private static final Type ITEM_LIST_TYPE = new TypeToken<List<CloudRankItem>>() { }.getType();
    private static final int MOCK_SERVER_MAX_BATCH = 200;
    private final Gson gson = new Gson();
    private final List<CloudRankItem> store = new ArrayList<>();
    private final AtomicInteger syncRequestCount = new AtomicInteger();
    private ServerSocket serverSocket;
    private Thread serverThread;
    private volatile boolean running;
    private volatile boolean truncateResponses;
    private volatile int truncateSyncResponseNumber;
    private volatile String responseOverride;
    private String baseUrl;
    private long seqId = 1L;

    @Before
    public void setUp() throws IOException {
        serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        running = true;
        baseUrl = "http://127.0.0.1:" + serverSocket.getLocalPort();
        serverThread = new Thread(this::serveLoop, "MockHttpRankServer");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    @After
    public void tearDown() throws IOException {
        running = false;
        if (serverSocket != null) {
            serverSocket.close();
        }
    }

    @Test
    public void healthUploadFetchAndSyncShouldSucceedThroughOkHttp() throws InterruptedException {
        AtomicReference<String> healthOk = new AtomicReference<>();
        CountDownLatch healthLatch = new CountDownLatch(1);
        CloudRankClient.checkHealth(baseUrl, Runnable::run, new CloudRankClient.ResultCallback<>() {
            @Override
            public void onSuccess(String result) {
                healthOk.set(result);
                healthLatch.countDown();
            }

            @Override
            public void onFailure(String errorMessage) {
                healthLatch.countDown();
            }
        });
        assertTrue(healthLatch.await(5, TimeUnit.SECONDS));
        assertNotNull(healthOk.get());

        // 上传两条不同分数记录
        CountDownLatch uploadLatch = new CountDownLatch(2);
        CloudRankClient.uploadRank(baseUrl,
                new CloudRankItem("胡欢欢", 980, GameDifficulty.NORMAL, 2000L, "u-1"),
                Runnable::run, countingCallback(uploadLatch));
        CloudRankClient.uploadRank(baseUrl,
                new CloudRankItem("李烨萍", 850, GameDifficulty.NORMAL, 1000L, "u-2"),
                Runnable::run, countingCallback(uploadLatch));
        assertTrue(uploadLatch.await(5, TimeUnit.SECONDS));

        // 批量同步（1 条重复 + 1 条新增）
        AtomicReference<CloudRankClient.SyncResult> syncRef = new AtomicReference<>();
        CountDownLatch syncLatch = new CountDownLatch(1);
        CloudRankClient.syncBatch(baseUrl, List.of(
                new CloudRankItem("胡欢欢", 980, GameDifficulty.NORMAL, 2000L, "u-1"),
                new CloudRankItem("王强", 1200, GameDifficulty.NORMAL, 3000L, "u-3")
        ), Runnable::run, new CloudRankClient.ResultCallback<>() {
            @Override
            public void onSuccess(CloudRankClient.SyncResult result) {
                syncRef.set(result);
                syncLatch.countDown();
            }

            @Override
            public void onFailure(String errorMessage) {
                syncLatch.countDown();
            }
        });
        assertTrue(syncLatch.await(5, TimeUnit.SECONDS));
        assertNotNull(syncRef.get());
        assertEquals(1, syncRef.get().synced());
        assertEquals(1, syncRef.get().skipped());

        // 拉取 NORMAL 榜单并校验服务端降序结果
        AtomicReference<List<ScoreRecord>> listRef = new AtomicReference<>();
        AtomicReference<String> errRef = new AtomicReference<>();
        CountDownLatch fetchLatch = new CountDownLatch(1);
        CloudRankClient.fetchRanks(baseUrl, GameDifficulty.NORMAL, Runnable::run,
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(List<ScoreRecord> result) {
                        listRef.set(result);
                        fetchLatch.countDown();
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        errRef.set(errorMessage);
                        fetchLatch.countDown();
                    }
                });
        assertTrue(fetchLatch.await(5, TimeUnit.SECONDS));
        assertNull(errRef.get());
        assertNotNull(listRef.get());
        assertEquals(3, listRef.get().size());
        assertEquals("王强", listRef.get().get(0).playerName());
        assertEquals(1200, listRef.get().get(0).score());
        assertEquals("胡欢欢", listRef.get().get(1).playerName());
        assertEquals("李烨萍", listRef.get().get(2).playerName());
    }

    @Test
    public void syncBatchShouldChunkMoreThan200RecordsAndAccumulateTotals() throws InterruptedException {
        List<CloudRankItem> records = new ArrayList<>();
        for (int i = 0; i < 240; i++) {
            records.add(new CloudRankItem("Pilot" + i, 100 + i, GameDifficulty.EASY,
                    10_000L + i, "chunk-round-" + i));
        }
        // 再混入 10 条重复 roundId，总计 250 条（超过服务端 200 条单批上限）。
        for (int i = 0; i < 10; i++) {
            records.add(new CloudRankItem("Pilot" + i, 100 + i, GameDifficulty.EASY,
                    10_000L + i, "chunk-round-" + i));
        }

        syncRequestCount.set(0);
        AtomicReference<CloudRankClient.SyncResult> resultRef = new AtomicReference<>();
        AtomicReference<String> errRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        CloudRankClient.syncBatch(baseUrl, records, Runnable::run,
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(CloudRankClient.SyncResult result) {
                        resultRef.set(result);
                        latch.countDown();
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        errRef.set(errorMessage);
                        latch.countDown();
                    }
                });
        assertTrue(latch.await(10, TimeUnit.SECONDS));
        assertNull(errRef.get());
        assertNotNull(resultRef.get());
        assertEquals(3, syncRequestCount.get());
        assertEquals(240, resultRef.get().synced());
        assertEquals(10, resultRef.get().skipped());

        // 再次同步同一批 250 条，全部应幂等跳过。
        AtomicReference<CloudRankClient.SyncResult> secondRef = new AtomicReference<>();
        CountDownLatch latch2 = new CountDownLatch(1);
        CloudRankClient.syncBatch(baseUrl, records, Runnable::run,
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(CloudRankClient.SyncResult result) {
                        secondRef.set(result);
                        latch2.countDown();
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        latch2.countDown();
                    }
                });
        assertTrue(latch2.await(10, TimeUnit.SECONDS));
        assertNotNull(secondRef.get());
        assertEquals(0, secondRef.get().synced());
        assertEquals(250, secondRef.get().skipped());
    }

    /** 连错地址可能收到 HTTP 200 的网页，业务报错也可能使用 HTTP 200。 */
    @Test
    public void httpOkShouldNotHideWrongEndpointOrServiceError() {
        assertRejectedReply("<html>Welcome</html>", "云榜响应格式异常，请检查服务器地址和端口");
        assertRejectedReply("{\"code\":500,\"message\":\"busy\"}", "busy");
    }

    private void assertRejectedReply(String body, String expectedError) {
        responseOverride = body;
        var item = new CloudRankItem("Pilot", 100, GameDifficulty.NORMAL, 1000L, "wrong-endpoint");
        var health = new ResultProbe<String>();
        var upload = new ResultProbe<CloudRankClient.UploadResult>();
        var sync = new ResultProbe<CloudRankClient.SyncResult>();
        CloudRankClient.checkHealth(baseUrl, Runnable::run, health);
        CloudRankClient.uploadRank(baseUrl, item, Runnable::run, upload);
        CloudRankClient.syncBatch(baseUrl, List.of(item), Runnable::run, sync);

        assertEquals(expectedError, health.assertFailure());
        assertEquals(expectedError, upload.assertFailure());
        assertEquals(expectedError, sync.assertFailure());
    }

    /** 单条上传兼容讲义的简短应答，健康检查和批量同步还要核对各自的结果。 */
    @Test
    public void codeAloneShouldOnlyConfirmSingleUpload() throws Exception {
        responseOverride = "{\"code\":200}";
        var item = new CloudRankItem("Pilot", 100, GameDifficulty.NORMAL, 1000L, "minimal");
        var upload = new ResultProbe<CloudRankClient.UploadResult>();
        var health = new ResultProbe<String>();
        var sync = new ResultProbe<CloudRankClient.SyncResult>();
        CloudRankClient.uploadRank(baseUrl, item, Runnable::run, upload);
        CloudRankClient.checkHealth(baseUrl, Runnable::run, health);
        CloudRankClient.syncBatch(baseUrl, List.of(item), Runnable::run, sync);

        assertTrue(upload.result.get(5, TimeUnit.SECONDS).inserted());
        health.assertFailure();
        sync.assertFailure();
    }

    @Test
    public void unconfirmedBatchShouldStopBeforeNextChunk() {
        responseOverride = "{\"code\":200,\"synced\":0,\"skipped\":0}";
        var first = new CloudRankItem("Pilot A", 100, GameDifficulty.EASY, 1000L, "a");
        var second = new CloudRankItem("Pilot B", 200, GameDifficulty.EASY, 2000L, "b");
        var sync = new ResultProbe<CloudRankClient.SyncResult>();
        CloudRankClient.syncBatch(baseUrl, List.of(first, second), 1, Runnable::run, sync);

        sync.assertFailure();
        assertEquals(1, syncRequestCount.get());
    }

    /** 已收到响应头仍可能中途断流，三个接口都要通知调用方失败。 */
    @Test
    public void interruptedResponseShouldReportFailureForFetchUploadAndHealth() throws Exception {
        truncateResponses = true;
        var fetch = new ResultProbe<List<ScoreRecord>>();
        var upload = new ResultProbe<CloudRankClient.UploadResult>();
        var health = new ResultProbe<String>();
        var item = new CloudRankItem("Pilot", 980, GameDifficulty.NORMAL, 2000L, "lost-response");

        CloudRankClient.fetchRanks(baseUrl, GameDifficulty.NORMAL, Runnable::run, fetch);
        CloudRankClient.uploadRank(baseUrl, item, Runnable::run, upload);
        CloudRankClient.checkHealth(baseUrl, Runnable::run, health);

        fetch.assertInterruptedResponse();
        upload.assertInterruptedResponse();
        health.assertInterruptedResponse();

        // 成绩已入库但响应丢失，重试同一局应返回已有记录。
        truncateResponses = false;
        var retry = new ResultProbe<CloudRankClient.UploadResult>();
        CloudRankClient.uploadRank(baseUrl, item, Runnable::run, retry);
        assertFalse(retry.result.get(5, TimeUnit.SECONDS).inserted());
    }

    @Test
    public void interruptedSecondChunkShouldStopAndAllowIdempotentRetry() throws Exception {
        var first = new CloudRankItem("Pilot A", 100, GameDifficulty.NORMAL, 1000L, "retry-a");
        var second = new CloudRankItem("Pilot B", 200, GameDifficulty.NORMAL, 2000L, "retry-b");
        var third = new CloudRankItem("Pilot C", 300, GameDifficulty.NORMAL, 3000L, "retry-c");
        List<CloudRankItem> records = List.of(first, second, third);
        truncateSyncResponseNumber = 2;

        var interrupted = new ResultProbe<CloudRankClient.SyncResult>();
        CloudRankClient.syncBatch(baseUrl, records, 1, Runnable::run, interrupted);
        interrupted.assertInterruptedResponse();
        assertEquals(2, syncRequestCount.get());

        // 第二批的写入已经提交，尚未发送的第三批在重试时补齐。
        var retry = new ResultProbe<CloudRankClient.SyncResult>();
        CloudRankClient.syncBatch(baseUrl, records, 1, Runnable::run, retry);
        assertEquals(new CloudRankClient.SyncResult(1, 2), retry.result.get(5, TimeUnit.SECONDS));
        assertEquals(5, syncRequestCount.get());
    }

    /** 失败回调已排队但尚未执行时取消同步，旧回调也应失效。 */
    @Test
    public void cancellingSyncShouldSuppressQueuedFailure() throws InterruptedException {
        truncateSyncResponseNumber = 1;
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var probe = new ResultProbe<CloudRankClient.SyncResult>();
        var item = new CloudRankItem("Pilot", 100, GameDifficulty.NORMAL, 1000L, "cancelled");
        var task = CloudRankClient.syncBatch(baseUrl, List.of(item), callbacks::add, probe);

        Runnable callback = callbacks.poll(5, TimeUnit.SECONDS);
        assertNotNull(callback);
        task.cancel();
        callback.run();
        assertEquals(0, probe.callbackCount.get());
    }

    // 覆盖模拟器宿主机、私网地址和本地域名，并与回环及公网地址对照。
    @Test
    public void localNetworkPermissionHostClassificationShouldMatchAndroid17Rules() {
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("10.0.2.2"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("192.168.1.10"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("172.16.0.5"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("172.31.255.254"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("169.254.1.2"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("100.64.0.1"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("fe80::1"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("fd12:3456::1"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("my-pc.local"));
        assertTrue(LocalNetworkPermission.requiresPermissionForHost("devbox"));

        assertFalse(LocalNetworkPermission.requiresPermissionForHost("127.0.0.1"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("localhost"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("::1"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("47.100.12.34"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("172.32.0.1"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("api.example.com"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("bad host name"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost("192.168.1.999"));
        assertFalse(LocalNetworkPermission.requiresPermissionForHost(""));
    }

    @Test
    public void serverConfigValidationHelpersShouldNormalizeInput() {
        assertEquals("10.0.2.2", ServerConfig.sanitizeHost("http://10.0.2.2/api"));
        assertEquals("192.168.1.25", ServerConfig.sanitizeHost("  192.168.1.25  "));
        assertTrue(ServerConfig.isValidHost("10.0.2.2"));
        assertFalse(ServerConfig.isValidHost("bad host name"));
        assertTrue(ServerConfig.isValidPort(8080));
        assertFalse(ServerConfig.isValidPort(0));
        assertFalse(ServerConfig.isValidPort(70000));
        assertEquals("http://10.0.2.2:8080", ServerConfig.buildHttpBaseUrl("10.0.2.2", 8080));
    }

    private <T> CloudRankClient.ResultCallback<T> countingCallback(CountDownLatch latch) {
        return new CloudRankClient.ResultCallback<>() {
            @Override
            public void onSuccess(T result) {
                latch.countDown();
            }

            @Override
            public void onFailure(String errorMessage) {
                latch.countDown();
            }
        };
    }

    private static final class ResultProbe<T> implements CloudRankClient.ResultCallback<T> {
        final CompletableFuture<T> result = new CompletableFuture<>();
        final AtomicInteger callbackCount = new AtomicInteger();

        @Override
        public void onSuccess(T value) {
            callbackCount.incrementAndGet();
            result.complete(value);
        }

        @Override
        public void onFailure(String errorMessage) {
            callbackCount.incrementAndGet();
            result.completeExceptionally(new IOException(errorMessage));
        }

        void assertInterruptedResponse() {
            assertEquals("unexpected end of stream", assertFailure());
        }

        String assertFailure() {
            ExecutionException error = assertThrows(ExecutionException.class,
                    () -> result.get(5, TimeUnit.SECONDS));
            assertEquals(1, callbackCount.get());
            return error.getCause().getMessage();
        }
    }

    private void serveLoop() {
        while (running) {
            try (Socket socket = serverSocket.accept()) {
                handleHttpConnection(socket);
            } catch (IOException ignored) {
                // 关闭 serverSocket 退出循环。
            }
        }
    }

    private void handleHttpConnection(Socket socket) throws IOException {
        InputStream in = new BufferedInputStream(socket.getInputStream());
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.isEmpty()) {
            return;
        }
        String[] parts = requestLine.split(" ");
        String method = parts[0];
        String path = parts.length > 1 ? parts[1] : "/";

        int contentLength = 0;
        String header;
        while ((header = readLine(in)) != null && !header.isEmpty()) {
            String lower = header.toLowerCase(Locale.ROOT);
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(header.substring("content-length:".length()).trim());
            }
        }
        String body = "";
        if (contentLength > 0) {
            byte[] buf = in.readNBytes(contentLength);
            body = new String(buf, StandardCharsets.UTF_8);
        }

        int statusCode = 200;
        String statusText = "OK";
        String responseJson;
        boolean truncate = truncateResponses;
        boolean sync = path.startsWith("/api/ranks/sync");
        if (sync) {
            truncate |= syncRequestCount.incrementAndGet() == truncateSyncResponseNumber;
        }
        if (responseOverride != null) {
            responseJson = responseOverride;
        } else if (path.startsWith("/api/health")) {
            responseJson = "{\"code\":200,\"status\":\"ok\"}";
        } else if (sync) {
            List<CloudRankItem> items = gson.fromJson(body, ITEM_LIST_TYPE);
            if (items.size() > MOCK_SERVER_MAX_BATCH) {
                statusCode = 400;
                statusText = "Bad Request";
                responseJson = "{\"code\":400,\"message\":\"Batch exceeds maximum size 200\"}";
            } else {
                int synced = 0;
                int skipped = 0;
                for (CloudRankItem item : items) {
                    if (insertDedup(item)) {
                        synced++;
                    } else {
                        skipped++;
                    }
                }
                responseJson = "{\"code\":200,\"synced\":" + synced + ",\"skipped\":" + skipped + "}";
            }
        } else if (path.startsWith("/api/ranks") && "POST".equalsIgnoreCase(method)) {
            CloudRankItem item = gson.fromJson(body, CloudRankItem.class);
            boolean inserted = insertDedup(item);
            JsonObject resp = new JsonObject();
            resp.addProperty("code", 200);
            resp.addProperty("inserted", inserted);
            resp.add("record", gson.toJsonTree(item));
            responseJson = gson.toJson(resp);
        } else {
            List<CloudRankItem> sorted;
            synchronized (store) {
                sorted = new ArrayList<>(store);
            }
            sorted.sort(Comparator.comparingInt((CloudRankItem i) -> i.score).reversed());
            responseJson = gson.toJson(sorted);
        }

        byte[] payload = responseJson.getBytes(StandardCharsets.UTF_8);
        OutputStream out = socket.getOutputStream();
        String headers = "HTTP/1.1 " + statusCode + " " + statusText + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        // 保留完整响应头和原长度，仅在响应体传输途中断开。
        out.write(payload, 0, truncate ? payload.length - 1 : payload.length);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] arr = buf.toByteArray();
                int len = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.US_ASCII);
            }
            buf.write(b);
            prev = b;
        }
        return buf.size() == 0 ? null : buf.toString(StandardCharsets.US_ASCII);
    }

    private boolean insertDedup(CloudRankItem item) {
        synchronized (store) {
            for (CloudRankItem existing : store) {
                if (item.roundId != null && item.roundId.equals(existing.roundId)) {
                    return false;
                }
            }
            item.id = seqId++;
            store.add(item);
            return true;
        }
    }
}
