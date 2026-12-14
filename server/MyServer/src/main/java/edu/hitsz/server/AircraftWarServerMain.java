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
        // 端口优先读取命令行参数，其次读取环境变量。数据目录取第三个参数，默认使用 data。
        int httpPort = parsePort(args.length > 0 ? args[0] : System.getenv("HTTP_PORT"),
                RankHttpServer.DEFAULT_PORT);
        int socketPort = parsePort(args.length > 1 ? args[1] : System.getenv("SOCKET_PORT"),
                BattleSocketServer.DEFAULT_PORT);
        Path dataDir = Path.of(args.length > 2 ? args[2] : "data");

        ServerRankDao rankDao = RankHttpServer.createDefaultDao(dataDir);
        RankHttpServer httpServer = new RankHttpServer(httpPort, rankDao);
        BattleSocketServer socketServer = new BattleSocketServer(socketPort);

        // JVM 正常退出时同时关闭两项服务，释放端口和数据库连接。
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

    /** 列出可供同网段真机连接的 IPv4 地址，模拟器另用 10.0.2.2 访问宿主机。 */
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

    /** 端口 0 表示由系统分配空闲端口，非法输入则使用默认值。 */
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
