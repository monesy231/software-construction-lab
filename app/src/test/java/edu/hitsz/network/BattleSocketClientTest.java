package edu.hitsz.network;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import edu.hitsz.application.GameDifficulty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Android 端 BattleSocketClient 与 BattleSessionHolder 单元测试：
 * 使用本机 ServerSocket 验证建连、换行分帧 JSON 收发、事件分发及页面交接缓冲重放。
 */
public class BattleSocketClientTest {
    private ServerSocket serverSocket;

    @Before
    public void setUp() throws IOException {
        serverSocket = new ServerSocket(0);
    }

    @After
    public void tearDown() throws IOException {
        BattleSessionHolder.getInstance().clearSession();
        if (serverSocket != null) {
            serverSocket.close();
        }
    }

    /** 用本机 Socket 检查每行一条 JSON 的收发顺序和最终比分。 */
    @Test
    public void clientShouldExchangeJsonLinesAndReceiveSettlement() throws Exception {
        List<String> serverReceived = new ArrayList<>();
        CountDownLatch serverDone = new CountDownLatch(1);
        Thread mockServerThread = new Thread(() -> {
            try (Socket conn = serverSocket.accept();
                 BufferedReader in = new BufferedReader(
                         new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(
                         new BufferedWriter(new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)),
                         true)) {
                String joinLine = in.readLine();
                serverReceived.add(joinLine);
                out.println("{\"type\":\"WAITING\",\"roomId\":\"R1\",\"difficulty\":\"NORMAL\",\"message\":\"waiting\"}");
                out.println("{\"type\":\"START\",\"roomId\":\"R1\",\"difficulty\":\"NORMAL\",\"selfName\":\"玩家A\",\"opponentName\":\"玩家B\"}");

                String stateLine = in.readLine();
                serverReceived.add(stateLine);
                out.println("{\"type\":\"OPPONENT_STATE\",\"opponentName\":\"玩家B\",\"opponentScore\":150,\"opponentHp\":180,\"opponentAlive\":true}");

                String deadLine = in.readLine();
                serverReceived.add(deadLine);
                out.println("{\"type\":\"GAME_OVER\",\"roomId\":\"R1\",\"difficulty\":\"NORMAL\",\"selfName\":\"玩家A\",\"selfScore\":220,\"opponentName\":\"玩家B\",\"opponentScore\":150,\"result\":\"WIN\",\"reason\":\"BOTH_DEAD\"}");
            } catch (IOException ignored) {
                // 测试收尾忽略连接关闭异常。
            } finally {
                serverDone.countDown();
            }
        });
        mockServerThread.start();

        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch oppLatch = new CountDownLatch(1);
        CountDownLatch overLatch = new CountDownLatch(1);
        AtomicReference<Integer> oppScoreRef = new AtomicReference<>();
        AtomicReference<BattleMessage> overRef = new AtomicReference<>();

        BattleSocketClient client = new BattleSocketClient(Runnable::run, new BattleSocketClient.Listener() {
            @Override
            public void onMatchStart(String roomId, GameDifficulty difficulty,
                                     String selfName, String opponentName) {
                startLatch.countDown();
            }

            @Override
            public void onOpponentState(String opponentName, int opponentScore, int opponentHp,
                                        boolean opponentAlive, boolean disconnected, String message) {
                oppScoreRef.set(opponentScore);
                oppLatch.countDown();
            }

            @Override
            public void onBattleOver(BattleMessage result) {
                overRef.set(result);
                overLatch.countDown();
            }
        });

        client.connectAndJoin("127.0.0.1", serverSocket.getLocalPort(), "玩家A", GameDifficulty.NORMAL, "R1");
        assertTrue(startLatch.await(4, TimeUnit.SECONDS));

        client.sendState(220, 190, true);
        assertTrue(oppLatch.await(4, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(150), oppScoreRef.get());

        client.sendDead(220);
        assertTrue(overLatch.await(4, TimeUnit.SECONDS));
        assertNotNull(overRef.get());
        assertEquals("WIN", overRef.get().result);
        assertEquals(Integer.valueOf(220), overRef.get().selfScore);

        client.disconnect();
        assertTrue(serverDone.await(4, TimeUnit.SECONDS));
        assertEquals(3, serverReceived.size());
        assertTrue(serverReceived.get(0).contains("\"type\":\"JOIN\""));
        assertTrue(serverReceived.get(1).contains("\"type\":\"STATE\""));
        assertTrue(serverReceived.get(2).contains("\"type\":\"DEAD\""));
    }

    /** 切换页面时即使暂时没有监听器，新页面也应收到最新比分。 */
    @Test
    public void sessionHolderShouldReplayBufferedOpponentStateOnAttach() {
        BattleSessionHolder holder = BattleSessionHolder.getInstance();
        holder.startSession(null, "MATCH-9", GameDifficulty.HARD, "P1", "P2");
        holder.onOpponentState("P2", 420, 120, true, false, null);

        AtomicReference<Integer> replayedScore = new AtomicReference<>();
        holder.attachListener(new BattleSocketClient.Listener() {
            @Override
            public void onOpponentState(String opponentName, int opponentScore, int opponentHp,
                                        boolean opponentAlive, boolean disconnected, String message) {
                replayedScore.set(opponentScore);
            }
        });
        assertEquals(Integer.valueOf(420), replayedScore.get());
    }

    /** 页面重建不能让阵亡者重新开局。最终结果到达后，也不应再弹出等待框。 */
    @Test
    public void reattachShouldRestoreWaitingUntilSettlementAndResetForNextRound() {
        BattleSessionHolder holder = BattleSessionHolder.getInstance();
        holder.startSession(null, "R1", GameDifficulty.NORMAL, "A", "B");
        holder.sendDead(120);
        holder.onWaitingOpponentFinish(120, "B", 140, 100);
        holder.onOpponentState("B", 230, 50, true, false, null);
        List<String> events = new ArrayList<>();
        BattleSocketClient.Listener listener = new BattleSocketClient.Listener() {
            @Override
            public void onWaitingOpponentFinish(int score, String name, int otherScore, int hp) {
                events.add(score + "/" + otherScore + "/" + hp);
            }

            @Override
            public void onBattleOver(BattleMessage result) {
                events.add(result.result);
            }
        };
        holder.attachListener(listener);
        assertEquals(List.of("120/230/50"), events);

        holder.detachListener(listener);
        BattleMessage result = new BattleMessage();
        result.result = "LOSE";
        holder.onBattleOver(result);
        holder.attachListener(listener);
        assertEquals(List.of("120/230/50", "LOSE"), events);

        holder.startSession(null, "R2", GameDifficulty.NORMAL, "A", "C");
        holder.attachListener(listener);
        assertEquals(2, events.size());
    }

    /** 先取消再尝试连接，客户端应保持关闭且不报告意外断线。 */
    @Test
    public void disconnectBeforeConnectCompletesShouldStayClosedWithoutErrorCallback() throws InterruptedException {
        CountDownLatch disconnectedCalled = new CountDownLatch(1);
        BattleSocketClient client = new BattleSocketClient(Runnable::run, new BattleSocketClient.Listener() {
            @Override
            public void onDisconnected(String reason) {
                disconnectedCalled.countDown();
            }
        });
        client.disconnect();
        client.connectAndJoin("127.0.0.1", serverSocket.getLocalPort(), "P1", GameDifficulty.NORMAL, "");
        assertTrue(client.isClosed());
        assertEquals(1, disconnectedCalled.getCount());
    }
}
