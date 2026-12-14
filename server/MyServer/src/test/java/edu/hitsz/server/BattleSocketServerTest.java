package edu.hitsz.server;

import com.google.gson.Gson;

import edu.hitsz.server.socket.BattlePacket;
import edu.hitsz.server.socket.BattleSocketServer;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 双人实时得分对战 TCP Socket 服务端端到端集成测试：
 * 覆盖快速匹配、指定房间号、实时得分/血量转发、一方先阵亡持续观战与双方阵亡胜负/平局裁决、断线处理。
 */
public class BattleSocketServerTest {
    private final Gson gson = new Gson();
    private BattleSocketServer server;

    @Before
    public void setUp() throws IOException {
        server = new BattleSocketServer(0);
        server.start();
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    /** 先阵亡的玩家仍能收到对手的分数变化，双方结束后各自收到结算。 */
    @Test
    public void quickMatchShouldStartForwardLiveScoresAndSettleWhenBothDie() throws IOException {
        try (TestClient p1 = new TestClient(server.getPort());
             TestClient p2 = new TestClient(server.getPort())) {

            p1.sendJson("{\"type\":\"JOIN\",\"playerName\":\"玩家A\",\"difficulty\":\"NORMAL\",\"roomId\":\"\"}");
            BattlePacket wait = p1.readPacket();
            assertEquals("WAITING", wait.type);

            p2.sendJson("{\"type\":\"JOIN\",\"playerName\":\"玩家B\",\"difficulty\":\"NORMAL\",\"roomId\":\"\"}");
            BattlePacket start1 = p1.readPacket();
            BattlePacket start2 = p2.readPacket();
            assertEquals("START", start1.type);
            assertEquals("START", start2.type);
            assertEquals(start1.roomId, start2.roomId);
            assertEquals("玩家B", start1.opponentName);
            assertEquals("玩家A", start2.opponentName);

            // 双向实时同步分数与血量。
            p1.sendJson("{\"type\":\"STATE\",\"score\":120,\"hp\":200,\"alive\":true}");
            BattlePacket p2SeesP1 = p2.readPacket();
            assertEquals("OPPONENT_STATE", p2SeesP1.type);
            assertEquals(Integer.valueOf(120), p2SeesP1.opponentScore);
            assertEquals(Integer.valueOf(200), p2SeesP1.opponentHp);
            assertTrue(p2SeesP1.opponentAlive);

            p2.sendJson("{\"type\":\"STATE\",\"score\":90,\"hp\":150,\"alive\":true}");
            BattlePacket p1SeesP2 = p1.readPacket();
            assertEquals("OPPONENT_STATE", p1SeesP2.type);
            assertEquals(Integer.valueOf(90), p1SeesP2.opponentScore);

            // 玩家A先阵亡，玩家B继续得分，玩家A仍能实时看到玩家B分数上涨。
            p1.sendJson("{\"type\":\"DEAD\",\"score\":120,\"hp\":0}");
            BattlePacket p2SeesDead = p2.readPacket();
            assertEquals("OPPONENT_DEAD", p2SeesDead.type);
            assertEquals(Integer.valueOf(120), p2SeesDead.opponentScore);
            assertFalse(p2SeesDead.opponentAlive);

            BattlePacket p1Waiting = p1.readPacket();
            assertEquals("WAITING_OPPONENT_FINISH", p1Waiting.type);
            assertEquals(Integer.valueOf(120), p1Waiting.selfScore);

            p2.sendJson("{\"type\":\"STATE\",\"score\":240,\"hp\":100,\"alive\":true}");
            BattlePacket p1SeesLiveClimb = p1.readPacket();
            assertEquals("OPPONENT_STATE", p1SeesLiveClimb.type);
            assertEquals(Integer.valueOf(240), p1SeesLiveClimb.opponentScore);

            // 玩家B阵亡，双方同时收到服务端权威裁决 GAME_OVER。
            p2.sendJson("{\"type\":\"DEAD\",\"score\":260,\"hp\":0}");
            BattlePacket over1 = p1.readPacket();
            BattlePacket over2 = p2.readPacket();

            assertEquals("GAME_OVER", over1.type);
            assertEquals("LOSE", over1.result);
            assertEquals(Integer.valueOf(120), over1.selfScore);
            assertEquals(Integer.valueOf(260), over1.opponentScore);
            assertEquals("BOTH_DEAD", over1.reason);

            assertEquals("GAME_OVER", over2.type);
            assertEquals("WIN", over2.result);
            assertEquals(Integer.valueOf(260), over2.selfScore);
            assertEquals(Integer.valueOf(120), over2.opponentScore);
            assertEquals("BOTH_DEAD", over2.reason);
        }
    }

    @Test
    public void equalScoresShouldSettleAsDraw() throws IOException {
        try (TestClient p1 = new TestClient(server.getPort());
             TestClient p2 = new TestClient(server.getPort())) {
            p1.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Alpha\",\"difficulty\":\"EASY\",\"roomId\":\"\"}");
            assertEquals("WAITING", p1.readPacket().type);
            p2.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Beta\",\"difficulty\":\"EASY\",\"roomId\":\"\"}");
            assertEquals("START", p1.readPacket().type);
            assertEquals("START", p2.readPacket().type);

            p1.sendJson("{\"type\":\"DEAD\",\"score\":300,\"hp\":0}");
            assertEquals("WAITING_OPPONENT_FINISH", p1.readPacket().type);
            assertEquals("OPPONENT_DEAD", p2.readPacket().type);

            p2.sendJson("{\"type\":\"DEAD\",\"score\":300,\"hp\":0}");
            BattlePacket over1 = p1.readPacket();
            BattlePacket over2 = p2.readPacket();
            assertEquals("DRAW", over1.result);
            assertEquals("DRAW", over2.result);
            assertEquals(Integer.valueOf(300), over1.selfScore);
            assertEquals(Integer.valueOf(300), over2.selfScore);
        }
    }

    /** 同一房间采用房主难度，并拒绝第三位玩家加入。 */
    @Test
    public void namedRoomShouldUnifyDifficultyAndRejectThirdClient() throws IOException {
        try (TestClient p1 = new TestClient(server.getPort());
             TestClient p2 = new TestClient(server.getPort());
             TestClient p3 = new TestClient(server.getPort())) {

            p1.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Host\",\"difficulty\":\"HARD\",\"roomId\":\"room42\"}");
            BattlePacket waiting = p1.readPacket();
            assertEquals("WAITING", waiting.type);
            assertEquals("ROOM42", waiting.roomId);

            // 第二位玩家以 EASY 加入 ROOM42，应自动统一为房主的 HARD 难度。
            p2.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Guest\",\"difficulty\":\"EASY\",\"roomId\":\"ROOM42\"}");
            BattlePacket start1 = p1.readPacket();
            BattlePacket start2 = p2.readPacket();
            assertEquals("START", start1.type);
            assertEquals("HARD", start1.difficulty);
            assertEquals("START", start2.type);
            assertEquals("HARD", start2.difficulty);

            p3.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Intruder\",\"difficulty\":\"HARD\",\"roomId\":\"ROOM42\"}");
            BattlePacket error = p3.readPacket();
            assertEquals("ERROR", error.type);
            assertNotNull(error.message);
        }
    }

    /** 断线方有 350 分，等待方有 200 分，等待方应立即收到 LOSE。 */
    @Test
    public void liveOpponentDisconnectWhileWaitingShouldTriggerSettlement() throws IOException {
        try (TestClient p1 = new TestClient(server.getPort());
             TestClient p2 = new TestClient(server.getPort())) {
            p1.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Waiter\",\"difficulty\":\"NORMAL\",\"roomId\":\"R99\"}");
            assertEquals("WAITING", p1.readPacket().type);
            p2.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Dropper\",\"difficulty\":\"NORMAL\",\"roomId\":\"R99\"}");
            assertEquals("START", p1.readPacket().type);
            assertEquals("START", p2.readPacket().type);

            p2.sendJson("{\"type\":\"STATE\",\"score\":350,\"hp\":180,\"alive\":true}");
            assertEquals("OPPONENT_STATE", p1.readPacket().type);

            p1.sendJson("{\"type\":\"DEAD\",\"score\":200,\"hp\":0}");
            assertEquals("WAITING_OPPONENT_FINISH", p1.readPacket().type);
            assertEquals("OPPONENT_DEAD", p2.readPacket().type);

            // 对手突然断开连接，等待中的玩家应立即收到结算而非永久卡死。
            p2.close();
            BattlePacket over1 = p1.readPacket();
            assertEquals("GAME_OVER", over1.type);
            assertEquals("LOSE", over1.result);
            assertEquals("OPPONENT_DISCONNECTED", over1.reason);
            assertEquals(Integer.valueOf(200), over1.selfScore);
            assertEquals(Integer.valueOf(350), over1.opponentScore);
        }
    }

    /** 对方先离开，留下的玩家继续得分直至阵亡，结算仍标记对方离线。 */
    @Test
    public void liveOpponentLeavingFirstShouldRemainTheReasonWhenTheSurvivorDies() throws IOException {
        try (TestClient active = new TestClient(server.getPort());
             TestClient leaving = new TestClient(server.getPort())) {
            active.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Active\",\"difficulty\":\"NORMAL\"}");
            assertEquals("WAITING", active.readPacket().type);
            leaving.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Leaving\",\"difficulty\":\"NORMAL\"}");
            assertEquals("START", active.readPacket().type);
            assertEquals("START", leaving.readPacket().type);

            leaving.sendJson("{\"type\":\"STATE\",\"score\":160,\"hp\":90,\"alive\":true}");
            assertEquals("OPPONENT_STATE", active.readPacket().type);
            leaving.sendJson("{\"type\":\"LEAVE\"}");
            BattlePacket opponentLeft = active.readPacket();
            assertEquals("OPPONENT_DEAD", opponentLeft.type);
            assertTrue(opponentLeft.disconnected);
            assertEquals(Integer.valueOf(160), opponentLeft.opponentScore);

            // 留下的一方继续游戏，最终分数照常用于结算。
            active.sendJson("{\"type\":\"DEAD\",\"score\":265,\"hp\":0}");
            BattlePacket result = active.readPacket();
            assertEquals("GAME_OVER", result.type);
            assertEquals("OPPONENT_DISCONNECTED", result.reason);
            assertEquals("WIN", result.result);
            assertEquals(Integer.valueOf(265), result.selfScore);
            assertEquals(Integer.valueOf(160), result.opponentScore);
        }
    }

    /** 阵亡后离开等待页保留已上报的分数，双方按正常阵亡结算。 */
    @Test
    public void leavingAfterReportingDeathShouldStillSettleAsBothDead() throws IOException {
        try (TestClient active = new TestClient(server.getPort());
             TestClient leaving = new TestClient(server.getPort())) {
            active.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Active\",\"difficulty\":\"NORMAL\"}");
            assertEquals("WAITING", active.readPacket().type);
            leaving.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Leaving\",\"difficulty\":\"NORMAL\"}");
            assertEquals("START", active.readPacket().type);
            assertEquals("START", leaving.readPacket().type);

            leaving.sendJson("{\"type\":\"DEAD\",\"score\":160,\"hp\":0}");
            BattlePacket opponentDead = active.readPacket();
            assertEquals("OPPONENT_DEAD", opponentDead.type);
            assertFalse(opponentDead.disconnected);
            assertEquals("WAITING_OPPONENT_FINISH", leaving.readPacket().type);
            // 已结束战斗的玩家离场时，服务器应保留其阵亡结果。
            leaving.sendJson("{\"type\":\"LEAVE\"}");
            leaving.expectEndOfStream();

            active.sendJson("{\"type\":\"DEAD\",\"score\":100,\"hp\":0}");
            BattlePacket result = active.readPacket();
            assertEquals("GAME_OVER", result.type);
            assertEquals("BOTH_DEAD", result.reason);
            assertEquals("LOSE", result.result);
            assertEquals(Integer.valueOf(100), result.selfScore);
            assertEquals(Integer.valueOf(160), result.opponentScore);
        }
    }

    @Test
    public void quickMatchShouldNotOverwriteCustomRoomNamedMatch1() throws IOException {
        try (TestClient customHost = new TestClient(server.getPort());
             TestClient quick1 = new TestClient(server.getPort());
             TestClient quick2 = new TestClient(server.getPort());
             TestClient customGuest = new TestClient(server.getPort())) {

            // 1. 房主先创建自定义房间 MATCH-1 并等待。
            customHost.sendJson("{\"type\":\"JOIN\",\"playerName\":\"CustomHost\",\"difficulty\":\"HARD\",\"roomId\":\"MATCH-1\"}");
            BattlePacket customWait = customHost.readPacket();
            assertEquals("WAITING", customWait.type);
            assertEquals("MATCH-1", customWait.roomId);

            // 2. 两名快速匹配玩家配对开局，不能覆盖自定义房间 MATCH-1。
            quick1.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Quick1\",\"difficulty\":\"NORMAL\",\"roomId\":\"\"}");
            assertEquals("WAITING", quick1.readPacket().type);
            quick2.sendJson("{\"type\":\"JOIN\",\"playerName\":\"Quick2\",\"difficulty\":\"NORMAL\",\"roomId\":\"\"}");
            BattlePacket quickStart1 = quick1.readPacket();
            BattlePacket quickStart2 = quick2.readPacket();
            assertEquals("START", quickStart1.type);
            assertEquals("START", quickStart2.type);
            assertEquals(quickStart1.roomId, quickStart2.roomId);
            assertFalse("MATCH-1".equals(quickStart1.roomId));

            // 3. 另一位玩家按自定义房间号 MATCH-1 加入，原房主应正常开局而非收到房间已满。
            customGuest.sendJson("{\"type\":\"JOIN\",\"playerName\":\"CustomGuest\",\"difficulty\":\"EASY\",\"roomId\":\"MATCH-1\"}");
            BattlePacket customStart1 = customHost.readPacket();
            BattlePacket customStart2 = customGuest.readPacket();
            assertEquals("START", customStart1.type);
            assertEquals("START", customStart2.type);
            assertEquals("MATCH-1", customStart1.roomId);
            assertEquals("MATCH-1", customStart2.roomId);
            assertEquals("HARD", customStart1.difficulty);
            assertEquals("HARD", customStart2.difficulty);
            assertEquals("CustomGuest", customStart1.opponentName);
            assertEquals("CustomHost", customStart2.opponentName);
        }
    }

    private final class TestClient implements Closeable {
        private final Socket socket;
        private final BufferedReader reader;
        private final PrintWriter writer;

        TestClient(int port) throws IOException {
            this.socket = new Socket("127.0.0.1", port);
            this.socket.setSoTimeout(4000);
            this.reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.writer = new PrintWriter(
                    new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)),
                    true);
        }

        void sendJson(String line) {
            writer.println(line);
        }

        BattlePacket readPacket() throws IOException {
            String line = reader.readLine();
            assertNotNull("Expected server JSON line before EOF", line);
            return gson.fromJson(line, BattlePacket.class);
        }

        void expectEndOfStream() throws IOException {
            assertNull(reader.readLine());
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
