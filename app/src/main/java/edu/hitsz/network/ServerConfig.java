package edu.hitsz.network;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.UUID;

/**
 * 服务端连接配置持久化工具：默认使用模拟器宿主机地址 10.0.2.2，HTTP 端口 8080，Socket 端口 8888。
 * 切换至局域网真机或云服务器部署时，只需修改此处保存的 IP 与端口，协议与代码不变。
 */
public final class ServerConfig {
    public static final String DEFAULT_HOST = "10.0.2.2";
    public static final int DEFAULT_HTTP_PORT = 8080;
    public static final int DEFAULT_SOCKET_PORT = 8888;

    private static final String PREFS_NAME = "network_settings";
    private static final String KEY_HOST = "server_host";
    private static final String KEY_HTTP_PORT = "http_port";
    private static final String KEY_SOCKET_PORT = "socket_port";
    private static final String KEY_PLAYER_NAME = "last_player_name";
    private static final String KEY_CLIENT_ID = "client_id";

    private final SharedPreferences prefs;

    public ServerConfig(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getHost() {
        String host = prefs.getString(KEY_HOST, DEFAULT_HOST);
        return isValidHost(host) ? host.trim() : DEFAULT_HOST;
    }

    public int getHttpPort() {
        int port = prefs.getInt(KEY_HTTP_PORT, DEFAULT_HTTP_PORT);
        return isValidPort(port) ? port : DEFAULT_HTTP_PORT;
    }

    public int getSocketPort() {
        int port = prefs.getInt(KEY_SOCKET_PORT, DEFAULT_SOCKET_PORT);
        return isValidPort(port) ? port : DEFAULT_SOCKET_PORT;
    }

    public String getHttpBaseUrl() {
        return buildHttpBaseUrl(getHost(), getHttpPort());
    }

    /** 主菜单、排行榜和对战大厅共用这份配置，HTTP 和 Socket 使用独立端口。 */
    public void saveEndpoint(String host, int httpPort, int socketPort) {
        prefs.edit()
                .putString(KEY_HOST, sanitizeHost(host))
                .putInt(KEY_HTTP_PORT, isValidPort(httpPort) ? httpPort : DEFAULT_HTTP_PORT)
                .putInt(KEY_SOCKET_PORT, isValidPort(socketPort) ? socketPort : DEFAULT_SOCKET_PORT)
                .apply();
    }

    public void resetEndpoint() {
        saveEndpoint(DEFAULT_HOST, DEFAULT_HTTP_PORT, DEFAULT_SOCKET_PORT);
    }

    public String getLastPlayerName() {
        String name = prefs.getString(KEY_PLAYER_NAME, "");
        return name == null ? "" : name;
    }

    public void saveLastPlayerName(String name) {
        if (name != null && !name.trim().isEmpty()) {
            prefs.edit().putString(KEY_PLAYER_NAME, name.trim()).apply();
        }
    }

    /** 为本机安装生成稳定的客户端标识，用于离线本地成绩同步云端时的幂等去重键。 */
    public String getOrCreateClientId() {
        String id = prefs.getString(KEY_CLIENT_ID, null);
        if (id == null || id.isBlank()) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString(KEY_CLIENT_ID, id).apply();
        }
        return id;
    }

    public static String sanitizeHost(String raw) {
        String host = parseHost(raw);
        return host == null ? DEFAULT_HOST : host;
    }

    /** 解析设置输入。主机字段允许 IPv6 方括号，端口由单独的字段提供。 */
    public static String parseHost(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.regionMatches(true, 0, "http://", 0, "http://".length())) {
            trimmed = trimmed.substring("http://".length());
        } else if (trimmed.regionMatches(true, 0, "https://", 0, "https://".length())) {
            trimmed = trimmed.substring("https://".length());
        }
        int slash = trimmed.indexOf('/');
        if (slash >= 0) {
            trimmed = trimmed.substring(0, slash);
        }
        trimmed = trimmed.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.contains(":")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        return isValidHost(trimmed) ? trimmed : null;
    }

    public static boolean isValidHost(String host) {
        if (host == null) {
            return false;
        }
        String trimmed = host.trim();
        if (trimmed.isEmpty() || trimmed.length() > 253) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == ':';
            if (!allowed) {
                return false;
            }
        }
        try {
            // 只检查语法，不做 DNS 查询，避免设置界面在主线程等待网络。
            return new URI("http://" + formatHostForUrl(trimmed)).getHost() != null;
        } catch (URISyntaxException invalidHost) {
            return false;
        }
    }

    public static boolean isValidPort(int port) {
        return port >= 1 && port <= 65535;
    }

    /** Socket 直接使用主机名，拼接 HTTP 地址时需用方括号区分 IPv6 地址与端口。 */
    public static String buildHttpBaseUrl(String host, int port) {
        String safeHost = sanitizeHost(host);
        int safePort = isValidPort(port) ? port : DEFAULT_HTTP_PORT;
        return "http://" + formatHostForUrl(safeHost) + ":" + safePort;
    }

    private static String formatHostForUrl(String host) {
        return host.contains(":") ? "[" + host + "]" : host;
    }
}
