package edu.hitsz.server.socket;

import com.google.gson.Gson;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * 服务端维护的单个客户端 Socket 会话及本局玩家实时状态。
 */
public final class PlayerSession {
    private static final Gson GSON = new Gson();

    private final String sessionId;
    private final Socket socket;
    private final PrintWriter writer;
    private final Object writeLock = new Object();

    private String playerName = "匿名飞行员";
    private String difficulty = "NORMAL";
    private String roomId;
    private int score;
    private int hp = 250;
    private boolean alive = true;
    private boolean disconnected;
    private boolean joined;

    public PlayerSession(String sessionId, Socket socket) throws IOException {
        this.sessionId = sessionId;
        this.socket = socket;
        this.writer = new PrintWriter(
                new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)),
                true);
    }

    public String getSessionId() {
        return sessionId;
    }

    public String getPlayerName() {
        return playerName;
    }

    public void setPlayerName(String playerName) {
        this.playerName = playerName;
    }

    public String getDifficulty() {
        return difficulty;
    }

    public void setDifficulty(String difficulty) {
        this.difficulty = difficulty;
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public int getScore() {
        return score;
    }

    public void setScore(int score) {
        this.score = Math.max(0, score);
    }

    public int getHp() {
        return hp;
    }

    public void setHp(int hp) {
        this.hp = Math.max(0, hp);
    }

    public boolean isAlive() {
        return alive;
    }

    public void setAlive(boolean alive) {
        this.alive = alive;
    }

    public boolean isDisconnected() {
        return disconnected;
    }

    public void markDisconnected() {
        this.disconnected = true;
    }

    public boolean isJoined() {
        return joined;
    }

    public void setJoined(boolean joined) {
        this.joined = joined;
    }

    /** 只检查本地连接状态，对端是否已经断开还需通过读写结果判断。 */
    public boolean isSocketOpen() {
        return !disconnected && !socket.isClosed() && socket.isConnected();
    }

    /** 发送一行完整 JSON 报文，结尾自带换行作为 TCP 帧边界。 */
    public boolean sendPacket(BattlePacket packet) {
        String json = GSON.toJson(packet);
        synchronized (writeLock) {
            if (disconnected || socket.isClosed()) {
                return false;
            }
            writer.println(json);
            return !writer.checkError();
        }
    }

    public void closeQuietly() {
        disconnected = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // 关闭连接时忽略次要 I/O 异常。
        }
    }
}
