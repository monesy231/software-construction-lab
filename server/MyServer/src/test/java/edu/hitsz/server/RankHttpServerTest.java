package edu.hitsz.server;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;

import edu.hitsz.server.http.CloudRankRecord;
import edu.hitsz.server.http.JsonFileServerRankDao;
import edu.hitsz.server.http.RankHttpServer;
import edu.hitsz.server.http.ServerRankDao;
import edu.hitsz.server.http.SqliteServerRankDao;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 云端全服排行榜 HTTP 服务端集成测试：验证 /api/health、POST/GET /api/ranks、
 * 分难度排序、roundId 幂等去重、批量同步及 SQLite/JSON 持久化。
 */
public class RankHttpServerTest {
    private static final Type RECORD_LIST_TYPE = new TypeToken<List<CloudRankRecord>>() { }.getType();

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private final Gson gson = new Gson();
    private RankHttpServer server;
    private Path dbPath;
    private String baseUrl;

    @Before
    public void setUp() throws IOException {
        dbPath = tempFolder.getRoot().toPath().resolve("test_cloud_rank.db");
        server = new RankHttpServer(0, new SqliteServerRankDao(dbPath));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getPort();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void healthEndpointShouldReturnOk() throws IOException {
        HttpResult res = get("/api/health");
        assertEquals(200, res.code);
        JsonObject json = gson.fromJson(res.body, JsonObject.class);
        assertEquals(200, json.get("code").getAsInt());
        assertEquals("ok", json.get("status").getAsString());
    }

    @Test
    public void minimalJsonPostAndGetShouldMatchLab5Spec() throws IOException {
        // 兼容实验五讲义最小格式：{"name":"胡欢欢","score":980}
        HttpResult r1 = post("/api/ranks", "{\"name\":\"李烨萍\",\"score\":850}");
        HttpResult r2 = post("/api/ranks", "{\"name\":\"胡欢欢\",\"score\":980}");
        assertEquals(200, r1.code);
        assertEquals(200, r2.code);

        HttpResult listRes = get("/api/ranks");
        assertEquals(200, listRes.code);
        List<CloudRankRecord> records = gson.fromJson(listRes.body, RECORD_LIST_TYPE);
        assertEquals(2, records.size());
        assertEquals("胡欢欢", records.get(0).getName());
        assertEquals(980, records.get(0).getScore());
        assertEquals("EASY", records.get(0).getDifficulty());
        assertEquals("李烨萍", records.get(1).getName());
        assertEquals(850, records.get(1).getScore());
    }

    @Test
    public void difficultyFilterAndOrderShouldSortByScoreThenPlayedAtDesc() throws IOException {
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "EasyA", 300, "EASY", 1000L, "r1")));
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "NormOld", 500, "NORMAL", 1000L, "r2")));
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "NormNew", 500, "NORMAL", 2000L, "r3")));
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "NormTop", 900, "NORMAL", 1500L, "r4")));
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "HardTop", 1200, "HARD", 1500L, "r5")));

        HttpResult normalRes = get("/api/ranks?difficulty=NORMAL&limit=10");
        assertEquals(200, normalRes.code);
        List<CloudRankRecord> normalRanks = gson.fromJson(normalRes.body, RECORD_LIST_TYPE);
        assertEquals(3, normalRanks.size());
        assertEquals("NormTop", normalRanks.get(0).getName());
        assertEquals("NormNew", normalRanks.get(1).getName());
        assertEquals("NormOld", normalRanks.get(2).getName());

        HttpResult hardRes = get("/api/ranks?difficulty=HARD");
        List<CloudRankRecord> hardRanks = gson.fromJson(hardRes.body, RECORD_LIST_TYPE);
        assertEquals(1, hardRanks.size());
        assertEquals("HardTop", hardRanks.get(0).getName());
    }

    /** 同一局先单独上传、再批量补传，榜单只应保留一条记录。 */
    @Test
    public void roundIdDeduplicationAndBatchSyncShouldBeIdempotent() throws IOException {
        CloudRankRecord round = new CloudRankRecord(0, "Alice", 640, "HARD", 5000L, "round-uuid-1");
        HttpResult first = post("/api/ranks", gson.toJson(round));
        HttpResult second = post("/api/ranks", gson.toJson(round));
        assertTrue(gson.fromJson(first.body, JsonObject.class).get("inserted").getAsBoolean());
        assertFalse(gson.fromJson(second.body, JsonObject.class).get("inserted").getAsBoolean());

        List<CloudRankRecord> batch = List.of(
                round,
                new CloudRankRecord(0, "Bob", 720, "HARD", 6000L, "round-uuid-2")
        );
        HttpResult sync1 = post("/api/ranks/sync", gson.toJson(batch));
        assertEquals(200, sync1.code);
        JsonObject syncJson1 = gson.fromJson(sync1.body, JsonObject.class);
        assertEquals(1, syncJson1.get("synced").getAsInt());
        assertEquals(1, syncJson1.get("skipped").getAsInt());

        HttpResult sync2 = post("/api/ranks/sync", gson.toJson(batch));
        JsonObject syncJson2 = gson.fromJson(sync2.body, JsonObject.class);
        assertEquals(0, syncJson2.get("synced").getAsInt());
        assertEquals(2, syncJson2.get("skipped").getAsInt());

        List<CloudRankRecord> hardRanks = gson.fromJson(get("/api/ranks?difficulty=HARD").body, RECORD_LIST_TYPE);
        assertEquals(2, hardRanks.size());
        assertEquals("Bob", hardRanks.get(0).getName());
        assertEquals("Alice", hardRanks.get(1).getName());
    }

    /** 重启 HTTP 服务并重新打开同一数据库，确认旧成绩仍能查到。 */
    @Test
    public void sqlitePersistenceShouldSurviveServerRestart() throws IOException {
        post("/api/ranks", gson.toJson(new CloudRankRecord(0, "PersistPilot", 888, "NORMAL", 9000L, "p-1")));
        server.stop();

        server = new RankHttpServer(0, new SqliteServerRankDao(dbPath));
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getPort();

        List<CloudRankRecord> records = gson.fromJson(get("/api/ranks?difficulty=NORMAL").body, RECORD_LIST_TYPE);
        assertEquals(1, records.size());
        assertEquals("PersistPilot", records.get(0).getName());
        assertEquals(888, records.get(0).getScore());
    }

    @Test
    public void invalidPayloadsShouldReturn400() throws IOException {
        assertEquals(400, post("/api/ranks", "{\"name\":\"   \",\"score\":100}").code);
        assertEquals(400, post("/api/ranks", "{\"name\":\"Pilot\",\"score\":-5}").code);
        assertEquals(400, post("/api/ranks", "not-valid-json").code);
    }

    @Test
    public void jsonFileFallbackDaoShouldPersistAndDeduplicate() {
        Path jsonPath = tempFolder.getRoot().toPath().resolve("fallback_rank.json");
        try (ServerRankDao dao = new JsonFileServerRankDao(jsonPath)) {
            assertTrue(dao.insert(new CloudRankRecord(0, "A", 100, "EASY", 10L, "k1")).isInserted());
            assertFalse(dao.insert(new CloudRankRecord(0, "A", 100, "EASY", 10L, "k1")).isInserted());
            assertTrue(dao.insert(new CloudRankRecord(0, "B", 250, "EASY", 20L, "k2")).isInserted());
        }
        try (ServerRankDao reopened = new JsonFileServerRankDao(jsonPath)) {
            List<CloudRankRecord> ranks = reopened.queryByDifficultyOrderByScoreDesc("EASY", 10);
            assertEquals(2, ranks.size());
            assertEquals("B", ranks.get(0).getName());
            assertEquals(250, ranks.get(0).getScore());
        }
    }

    private HttpResult get(String path) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        return readResult(conn);
    }

    private HttpResult post(String path, String body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        return readResult(conn);
    }

    private HttpResult readResult(HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        conn.disconnect();
        return new HttpResult(code, body);
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }
}
