package edu.hitsz.server.socket;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 基于原生 ServerSocket 的双人实时得分对战服务端（默认监听 8888 端口）。
 * 每接受一个客户端 Socket 开启独立子线程，按 UTF-8 换行分帧（readLine / println）收发 JSON 报文。
 */
public final class BattleSocketServer {
    public static final int DEFAULT_PORT = 8888;

    private final int configuredPort;
    private final BattleMatchmaker matchmaker = new BattleMatchmaker();
    private final Gson gson = new Gson();
    private final AtomicInteger sessionSeq = new AtomicInteger(1);
    private final Set<PlayerSession> activeSessions = ConcurrentHashMap.newKeySet();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;

    public BattleSocketServer(int port) {
        this.configuredPort = port;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress("0.0.0.0", configuredPort));
        running = true;

        acceptThread = new Thread(this::acceptLoop, "BattleSocketAccept");
        acceptThread.setDaemon(false);
        acceptThread.start();
        System.out.println("[SOCKET] 双人对战服务端已启动，监听端口: " + getPort());
    }

    public int getPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : configuredPort;
    }

    /** 关闭监听套接字唤醒 accept，再逐个关闭客户端连接，让阻塞的读取退出。 */
    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // 停止服务端时忽略关闭异常。
            }
            serverSocket = null;
        }
        for (PlayerSession session : activeSessions) {
            session.closeQuietly();
        }
        activeSessions.clear();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                client.setTcpNoDelay(true);
                String sessionId = "P" + sessionSeq.getAndIncrement();
                PlayerSession session = new PlayerSession(sessionId, client);
                activeSessions.add(session);
                System.out.println("[SOCKET] 接受客户端连接 " + sessionId + " from " + client.getRemoteSocketAddress());
                Thread worker = new Thread(() -> handleClient(session, client), "BattleClient-" + sessionId);
                worker.setDaemon(true);
                worker.start();
            } catch (SocketException e) {
                if (running) {
                    System.err.println("[SOCKET] accept 异常: " + e.getMessage());
                }
            } catch (IOException e) {
                if (running) {
                    System.err.println("[SOCKET] accept I/O 异常: " + e.getMessage());
                }
            }
        }
    }

    /** 每行读取一条 JSON 消息。收到 LEAVE、读到流末尾或读取失败时，都由 finally 清理会话。 */
    private void handleClient(PlayerSession session, Socket client) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if ("bye".equalsIgnoreCase(trimmed)) {
                    break;
                }
                BattlePacket packet;
                try {
                    packet = gson.fromJson(trimmed, BattlePacket.class);
                } catch (JsonSyntaxException e) {
                    session.sendPacket(BattlePacket.error("JSON 报文格式错误"));
                    continue;
                }
                if (packet == null || packet.type == null) {
                    session.sendPacket(BattlePacket.error("缺少报文类型 type"));
                    continue;
                }
                switch (packet.type) {
                    case "JOIN" -> matchmaker.handleJoin(session, packet);
                    case "STATE" -> matchmaker.handleState(session, packet);
                    case "DEAD" -> matchmaker.handleDead(session, packet);
                    case "LEAVE" -> {
                        return;
                    }
                    default -> session.sendPacket(BattlePacket.error("未知报文类型: " + packet.type));
                }
            }
        } catch (IOException e) {
            if (running && !session.isDisconnected()) {
                System.out.println("[SOCKET] 客户端连接中断 " + session.getSessionId() + ": " + e.getMessage());
            }
        } finally {
            activeSessions.remove(session);
            matchmaker.handleDisconnect(session);
            session.closeQuietly();
        }
    }

    /** 独立启动双人对战 Socket 服务（便于单独调试或演示）。 */
    public static void main(String[] args) throws IOException {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0].trim());
            } catch (NumberFormatException ignored) {
                port = DEFAULT_PORT;
            }
        }
        BattleSocketServer socketServer = new BattleSocketServer(port);
        Runtime.getRuntime().addShutdownHook(new Thread(socketServer::stop));
        socketServer.start();
    }
}
