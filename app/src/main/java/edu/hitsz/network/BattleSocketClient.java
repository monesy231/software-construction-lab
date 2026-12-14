package edu.hitsz.network;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import edu.hitsz.application.GameDifficulty;

/**
 * 双人对战使用一条 TCP 长连接，每行传送一条 UTF-8 编码的 JSON 消息。
 * 读取线程建连并发送 JOIN，随后阻塞等待服务端推送。
 * 写入线程按顺序发送后续消息，游戏循环无需等待网络。
 * 大厅传入 getMainExecutor()，让页面在主线程处理匹配和比分更新。
 */
public final class BattleSocketClient {
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final Gson GSON = new Gson();

    public interface Listener {
        default void onConnected() {
        }

        default void onWaiting(String roomId, GameDifficulty difficulty, String message) {
        }

        default void onMatchStart(String roomId, GameDifficulty difficulty,
                                  String selfName, String opponentName) {
        }

        default void onOpponentState(String opponentName, int opponentScore, int opponentHp,
                                     boolean opponentAlive, boolean disconnected, String message) {
        }

        default void onWaitingOpponentFinish(int selfScore, String opponentName,
                                             int opponentScore, int opponentHp) {
        }

        default void onBattleOver(BattleMessage result) {
        }

        default void onError(String message) {
        }

        default void onDisconnected(String reason) {
        }
    }

    private final Executor callbackExecutor;
    private final ExecutorService sendExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "BattleSocketWriter");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object writerLock = new Object();

    private volatile Listener listener;
    private volatile Socket socket;
    private PrintWriter writer;

    public BattleSocketClient(Executor callbackExecutor, Listener listener) {
        this.callbackExecutor = callbackExecutor;
        this.listener = listener;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public boolean isClosed() {
        return closed.get();
    }

    /** 在子线程中建立 TCP 连接、发送 JOIN 请求并持续监听服务端推送报文。 */
    public void connectAndJoin(String host, int port, String playerName,
                               GameDifficulty difficulty, String roomId) {
        Thread readerThread = new Thread(() -> runConnectionLoop(host, port, playerName, difficulty, roomId),
                "BattleSocketReader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void runConnectionLoop(String host, int port, String playerName,
                                   GameDifficulty difficulty, String roomId) {
        Socket localSocket = null;
        try {
            localSocket = new Socket();
            // 先暴露套接字引用，便于用户在连接阻塞期间点击“取消匹配”时立刻 close() 中断 connect()。
            this.socket = localSocket;
            if (closed.get()) {
                closeSocketQuietly(localSocket);
                return;
            }
            localSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            localSocket.setTcpNoDelay(true);

            BufferedReader in = new BufferedReader(
                    new InputStreamReader(localSocket.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(
                    new BufferedWriter(new OutputStreamWriter(localSocket.getOutputStream(), StandardCharsets.UTF_8)),
                    true);
            synchronized (writerLock) {
                this.writer = out;
            }
            if (closed.get()) {
                closeSocketQuietly(localSocket);
                return;
            }
            dispatch(Listener::onConnected);

            // 建连后立即发送 JOIN 报文申请匹配或加入指定房间。
            writeLineNow(GSON.toJson(BattleMessage.join(playerName, difficulty, roomId)));

            String line;
            while (!closed.get() && (line = in.readLine()) != null) {
                handleIncomingLine(line);
            }
            if (!closed.get()) {
                closed.set(true);
                dispatch(l -> l.onDisconnected("服务端已关闭连接"));
            }
        } catch (IOException e) {
            if (!closed.get()) {
                closed.set(true);
                String reason = e.getMessage() == null || e.getMessage().isBlank()
                        ? "无法连接对战服务器" : e.getMessage();
                dispatch(l -> l.onDisconnected(reason));
            }
        } finally {
            closeSocketQuietly(localSocket);
            sendExecutor.shutdownNow();
        }
    }

    /** 按 type 分发消息，普通阵亡和中途离线共用 OPPONENT_DEAD，通过 disconnected 区分。 */
    private void handleIncomingLine(String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        BattleMessage msg;
        try {
            msg = GSON.fromJson(trimmed, BattleMessage.class);
        } catch (JsonSyntaxException e) {
            return;
        }
        if (msg == null || msg.type == null) {
            return;
        }
        switch (msg.type) {
            case "WAITING" -> {
                GameDifficulty diff = GameDifficulty.fromName(msg.difficulty);
                String room = msg.roomId == null ? "" : msg.roomId;
                String text = msg.message == null ? "正在等待对手加入…" : msg.message;
                dispatch(l -> l.onWaiting(room, diff, text));
            }
            case "START" -> {
                GameDifficulty diff = GameDifficulty.fromName(msg.difficulty);
                String room = msg.roomId == null ? "" : msg.roomId;
                String self = msg.selfName == null ? "我方" : msg.selfName;
                String opponent = msg.opponentName == null ? "对手" : msg.opponentName;
                dispatch(l -> l.onMatchStart(room, diff, self, opponent));
            }
            case "OPPONENT_STATE" -> {
                String opp = msg.opponentName == null ? "对手" : msg.opponentName;
                int oppScore = msg.opponentScore == null ? 0 : msg.opponentScore;
                int oppHp = msg.opponentHp == null ? 0 : msg.opponentHp;
                boolean oppAlive = msg.opponentAlive == null || msg.opponentAlive;
                dispatch(l -> l.onOpponentState(opp, oppScore, oppHp, oppAlive, false, null));
            }
            case "OPPONENT_DEAD" -> {
                String opp = msg.opponentName == null ? "对手" : msg.opponentName;
                int oppScore = msg.opponentScore == null ? 0 : msg.opponentScore;
                boolean disc = Boolean.TRUE.equals(msg.disconnected);
                String text = msg.message == null ? (disc ? "对手已断开连接" : "对手已阵亡") : msg.message;
                dispatch(l -> l.onOpponentState(opp, oppScore, 0, false, disc, text));
            }
            case "WAITING_OPPONENT_FINISH" -> {
                int selfScore = msg.selfScore == null ? 0 : msg.selfScore;
                String opp = msg.opponentName == null ? "对手" : msg.opponentName;
                int oppScore = msg.opponentScore == null ? 0 : msg.opponentScore;
                int oppHp = msg.opponentHp == null ? 0 : msg.opponentHp;
                dispatch(l -> l.onWaitingOpponentFinish(selfScore, opp, oppScore, oppHp));
            }
            case "GAME_OVER" -> dispatch(l -> l.onBattleOver(msg));
            case "ERROR" -> {
                String text = msg.message == null ? "服务端返回错误" : msg.message;
                dispatch(l -> l.onError(text));
            }
            default -> {
                // 忽略未知扩展消息，保持协议前向兼容。
            }
        }
    }

    /** 发送实时得分与生命状态帧。 */
    public void sendState(int score, int hp, boolean alive) {
        sendAsync(BattleMessage.state(score, hp, alive));
    }

    /** 发送本方阵亡及最终得分帧。 */
    public void sendDead(int finalScore) {
        sendAsync(BattleMessage.dead(finalScore));
    }

    /** 主动断开连接：先尝试通知服务端 LEAVE，再关闭 Socket 与写线程。 */
    public void disconnect() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Socket currentSocket = this.socket;
        try {
            sendExecutor.execute(() -> {
                writeLineNow(GSON.toJson(BattleMessage.leave()));
                closeSocketQuietly(currentSocket);
            });
            sendExecutor.shutdown();
        } catch (RuntimeException ignored) {
            closeSocketQuietly(currentSocket);
        }
    }

    private void sendAsync(BattleMessage message) {
        if (closed.get() || sendExecutor.isShutdown()) {
            return;
        }
        String json = GSON.toJson(message);
        try {
            sendExecutor.execute(() -> writeLineNow(json));
        } catch (RuntimeException ignored) {
            // 连接已关闭时忽略尾帧。
        }
    }

    /** 建连线程发送 JOIN，写线程发送后续报文，二者共用同一把写锁。 */
    private void writeLineNow(String json) {
        synchronized (writerLock) {
            if (writer != null) {
                writer.println(json);
            }
        }
    }

    /** 回调执行时再读取监听器，页面切换时已排队的消息就能交给新的监听器。 */
    private void dispatch(java.util.function.Consumer<Listener> action) {
        callbackExecutor.execute(() -> {
            Listener current = this.listener;
            if (current != null) {
                action.accept(current);
            }
        });
    }

    private static void closeSocketQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 忽略关闭阶段次要异常。
            }
        }
    }
}
