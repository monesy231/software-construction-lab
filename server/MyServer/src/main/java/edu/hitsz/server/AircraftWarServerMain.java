package edu.hitsz.server;

import edu.hitsz.server.http.RankHttpServer;
import edu.hitsz.server.http.ServerRankDao;
import edu.hitsz.server.socket.BattleSocketServer;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * AircraftWar2026 实验五统一服务端启动入口：
 * 同时启动云端排行榜 HTTP 服务（默认 8080）与双人实时对战 TCP Socket 服务（默认 8888）。
 *
 * 支持命令行参数覆盖端口与数据目录：
 *   java -jar aircraft-war-server-all.jar [httpPort] [socketPort] [dataDir]
 */
public final class AircraftWarServerMain {

    private AircraftWarServerMain() {
    }

    public static void main(String[] args) throws IOException {
        int httpPort = parsePort(args.length > 0 ? args[0] : System.getenv("HTTP_PORT"),
                RankHttpServer.DEFAULT_PORT);
        int socketPort = parsePort(args.length > 1 ? args[1] : System.getenv("SOCKET_PORT"),
                BattleSocketServer.DEFAULT_PORT);
        Path dataDir = Path.of(args.length > 2 ? args[2] : "data");

        ServerRankDao rankDao = RankHttpServer.createDefaultDao(dataDir);
        RankHttpServer httpServer = new RankHttpServer(httpPort, rankDao);
        BattleSocketServer socketServer = new BattleSocketServer(socketPort);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n正在关闭 AircraftWar 服务端...");
            socketServer.stop();
            httpServer.stop();
        }, "ServerShutdownHook"));

        httpServer.start();
        socketServer.start();
        printStartupBanner(httpServer.getPort(), socketServer.getPort(), dataDir);
    }

    private static void printStartupBanner(int httpPort, int socketPort, Path dataDir) {
        System.out.println("============================================================");
        System.out.println("  AircraftWar2026 独立 Java 服务端已就绪");
        System.out.println("  云端排行榜 HTTP   : http://0.0.0.0:" + httpPort + "/api/ranks");
        System.out.println("  双人对战 Socket   : tcp://0.0.0.0:" + socketPort);
        System.out.println("  数据存储目录      : " + dataDir.toAbsolutePath());
        System.out.println("  Android 模拟器连接: 10.0.2.2 (HTTP " + httpPort + " / Socket " + socketPort + ")");
        List<String> lanIps = discoverLanIps();
        if (!lanIps.isEmpty()) {
            System.out.println("  本机局域网 IP     : " + String.join(", ", lanIps));
        }
        System.out.println("  按 Ctrl+C 停止服务端");
        System.out.println("============================================================");
    }

    private static List<String> discoverLanIps() {
        List<String> ips = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        ips.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
            // 某些受限环境可能禁止枚举网卡，不影响服务监听。
        }
        return ips;
    }

    private static int parsePort(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int port = Integer.parseInt(raw.trim());
            return (port >= 0 && port <= 65535) ? port : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
