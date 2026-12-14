package edu.hitsz.server.http;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 基于 JDK 自带 HttpServer 的云端排行榜服务端（默认端口 8080）。
 * 提供 POST /api/ranks、GET /api/ranks、POST /api/ranks/sync 与 GET /api/health 接口。
 */
public final class RankHttpServer {
    public static final int DEFAULT_PORT = 8080;
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_BODY_BYTES = 128 * 1024;
    private static final int MAX_SYNC_BATCH = 200;
    private static final Type RECORD_LIST_TYPE = new TypeToken<List<CloudRankRecord>>() { }.getType();

    private final int configuredPort;
    private final ServerRankDao dao;
    private final Gson gson = new Gson();
    private HttpServer server;
    private ExecutorService executor;

    public RankHttpServer(int port, ServerRankDao dao) {
        this.configuredPort = port;
        this.dao = dao;
    }

    /** 优先使用 SQLite，初始化失败时改用同一目录下的 JSON 文件。 */
    public static ServerRankDao createDefaultDao(Path dataDir) {
        try {
            return new SqliteServerRankDao(dataDir.resolve("cloud_rank.db"));
        } catch (RuntimeException e) {
            System.err.println("[HTTP] SQLite 初始化失败，回退至 JSON 持久化: " + e.getMessage());
            return new JsonFileServerRankDao(dataDir.resolve("cloud_rank.json"));
        }
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            return;
        }
        server = HttpServer.create(new InetSocketAddress("0.0.0.0", configuredPort), 32);
        executor = Executors.newFixedThreadPool(8, task -> {
            Thread thread = new Thread(task, "RankHttpWorker");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/api/ranks", this::handleRanks);
        server.createContext("/api/ranks/sync", this::handleSync);
        server.createContext("/api/health", this::handleHealth);
        server.start();
        System.out.println("[HTTP] 云端排行榜服务已启动，监听端口: " + getPort());
    }

    public int getPort() {
        return server != null ? server.getAddress().getPort() : configuredPort;
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        dao.close();
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        try {
            if (handleCorsPreflight(exchange)) {
                return;
            }
            JsonObject payload = new JsonObject();
            payload.addProperty("code", 200);
            payload.addProperty("status", "ok");
            payload.addProperty("service", "AircraftWarRankServer");
            sendJson(exchange, 200, gson.toJson(payload));
        } finally {
            exchange.close();
        }
    }

    /** 同一路径按请求方法分流，POST 保存成绩，GET 返回榜单。 */
    private void handleRanks(HttpExchange exchange) throws IOException {
        try {
            if (handleCorsPreflight(exchange)) {
                return;
            }
            String method = exchange.getRequestMethod();
            if ("POST".equalsIgnoreCase(method)) {
                handlePostRank(exchange);
            } else if ("GET".equalsIgnoreCase(method)) {
                handleGetRanks(exchange);
            } else {
                sendError(exchange, 405, "Method Not Allowed");
            }
        } catch (IllegalArgumentException | JsonSyntaxException e) {
            sendError(exchange, 400, e.getMessage() == null ? "Invalid request" : e.getMessage());
        } catch (Exception e) {
            System.err.println("[HTTP] 处理 /api/ranks 异常: " + e.getMessage());
            sendError(exchange, 500, "Internal Server Error");
        } finally {
            exchange.close();
        }
    }

    /** 携带已有 roundId 的请求返回原记录和 inserted=false，便于客户端安全重试。 */
    private void handlePostRank(HttpExchange exchange) throws IOException {
        String body = readBodyUtf8(exchange);
        CloudRankRecord incoming = gson.fromJson(body, CloudRankRecord.class);
        if (incoming == null) {
            sendError(exchange, 400, "Request body is empty");
            return;
        }
        ServerRankDao.InsertResult result = dao.insert(incoming);
        JsonObject response = new JsonObject();
        response.addProperty("code", 200);
        response.addProperty("message", result.isInserted() ? "ok" : "duplicate_ignored");
        response.addProperty("inserted", result.isInserted());
        response.add("record", gson.toJsonTree(result.getRecord()));
        System.out.println("[HTTP] POST /api/ranks -> name=" + result.getRecord().getName()
                + ", score=" + result.getRecord().getScore()
                + ", difficulty=" + result.getRecord().getDifficulty()
                + ", inserted=" + result.isInserted());
        sendJson(exchange, 200, gson.toJson(response));
    }

    /** 指定有效难度时只查该难度，否则返回所有难度的总榜。 */
    private void handleGetRanks(HttpExchange exchange) throws IOException {
        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        String difficulty = params.get("difficulty");
        int limit = parseIntOrDefault(params.get("limit"), DEFAULT_LIMIT);
        List<CloudRankRecord> records = CloudRankRecord.isSpecificDifficulty(difficulty)
                ? dao.queryByDifficultyOrderByScoreDesc(difficulty, limit)
                : dao.queryAllOrderByScoreDesc(limit);
        sendJson(exchange, 200, gson.toJson(records));
    }

    /** 逐条写入并统计新增数，空记录和重复局号计入跳过数。 */
    private void handleSync(HttpExchange exchange) throws IOException {
        try {
            if (handleCorsPreflight(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "Method Not Allowed");
                return;
            }
            String body = readBodyUtf8(exchange);
            List<CloudRankRecord> incomingList = gson.fromJson(body, RECORD_LIST_TYPE);
            if (incomingList == null) {
                sendError(exchange, 400, "Expected JSON array of rank records");
                return;
            }
            if (incomingList.size() > MAX_SYNC_BATCH) {
                sendError(exchange, 400, "Batch exceeds maximum size " + MAX_SYNC_BATCH);
                return;
            }
            int synced = 0;
            int skipped = 0;
            for (CloudRankRecord item : incomingList) {
                if (item == null) {
                    skipped++;
                    continue;
                }
                ServerRankDao.InsertResult res = dao.insert(item);
                if (res.isInserted()) {
                    synced++;
                } else {
                    skipped++;
                }
            }
            JsonObject response = new JsonObject();
            response.addProperty("code", 200);
            response.addProperty("synced", synced);
            response.addProperty("skipped", skipped);
            System.out.println("[HTTP] POST /api/ranks/sync -> synced=" + synced + ", skipped=" + skipped);
            sendJson(exchange, 200, gson.toJson(response));
        } catch (IllegalArgumentException | JsonSyntaxException e) {
            sendError(exchange, 400, e.getMessage() == null ? "Invalid sync payload" : e.getMessage());
        } catch (Exception e) {
            System.err.println("[HTTP] 处理 /api/ranks/sync 异常: " + e.getMessage());
            sendError(exchange, 500, "Internal Server Error");
        } finally {
            exchange.close();
        }
    }

    private boolean handleCorsPreflight(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return true;
        }
        return false;
    }

    /** 边读边检查字节数，避免把超出上限的请求体全部加载到内存。 */
    private String readBodyUtf8(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody();
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int total = 0;
            int n;
            while ((n = is.read(chunk)) != -1) {
                total += n;
                if (total > MAX_BODY_BYTES) {
                    throw new IllegalArgumentException("Request body too large");
                }
                buffer.write(chunk, 0, n);
            }
            return buffer.toString(StandardCharsets.UTF_8);
        }
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("code", status);
        err.addProperty("message", message);
        sendJson(exchange, status, gson.toJson(err));
    }

    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static int parseIntOrDefault(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /** 独立启动云端排行榜 HTTP 服务（便于单独调试或演示）。 */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? parseIntOrDefault(args[0], DEFAULT_PORT) : DEFAULT_PORT;
        Path dataDir = Path.of("data");
        RankHttpServer httpServer = new RankHttpServer(port, createDefaultDao(dataDir));
        Runtime.getRuntime().addShutdownHook(new Thread(httpServer::stop));
        httpServer.start();
    }
}
