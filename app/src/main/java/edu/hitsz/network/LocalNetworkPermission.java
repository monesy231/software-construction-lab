package edu.hitsz.network;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Locale;

/**
 * Android 17（API 37）局域网访问权限辅助类：
 * 当应用 targetSdk >= 37 且在 Android 17+ 设备上访问局域网 IP / 局域网主机名时，
 * 必须声明并在运行时申请 Manifest.permission.ACCESS_LOCAL_NETWORK，否则 Socket 与 OkHttp 请求会被系统拦截。
 */
public final class LocalNetworkPermission {
    public static final int REQUEST_CODE = 1005;

    private LocalNetworkPermission() {
    }

    public static boolean isAndroid17OrHigher() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN;
    }

    /**
     * 判断当前上下文访问目标主机时是否已具备所需的局域网权限。
     * Android 16 及以下，或访问公网 IP / 回环地址时直接返回 true。
     */
    public static boolean hasPermissionForHost(Context context, String host) {
        if (!isAndroid17OrHigher() || !requiresPermissionForHost(host)) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 在 Android 17+ 设备上发起运行时 ACCESS_LOCAL_NETWORK 权限申请。 */
    public static void request(Activity activity) {
        if (isAndroid17OrHigher()) {
            activity.requestPermissions(
                    new String[] { Manifest.permission.ACCESS_LOCAL_NETWORK },
                    REQUEST_CODE);
        }
    }

    /** 解析 Activity.onRequestPermissionsResult 回调，判断本次是否授予了局域网访问权限。 */
    public static boolean isGrantedResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQUEST_CODE || permissions == null || grantResults == null) {
            return false;
        }
        int len = Math.min(permissions.length, grantResults.length);
        for (int i = 0; i < len; i++) {
            if (Manifest.permission.ACCESS_LOCAL_NETWORK.equals(permissions[i])) {
                return grantResults[i] == PackageManager.PERMISSION_GRANTED;
            }
        }
        return false;
    }

    /**
     * 判断目标主机是否属于局域网 / 私有网段地址（RFC 1918、链路本地、CGNAT、ULA、.local 等）。
     * 纯 Java 实现，便于 JVM 单元测试直接覆盖各类 IPv4/IPv6 与域名场景。
     */
    public static boolean requiresPermissionForHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            return false;
        }
        String host = ServerConfig.sanitizeHost(rawHost).toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        // 回环地址不属于局域网通信。
        if ("localhost".equals(host) || "::1".equals(host)) {
            return false;
        }
        int[] ipv4 = parseIpv4(host);
        if (ipv4 != null) {
            int a = ipv4[0];
            int b = ipv4[1];
            if (a == 127) {
                return false;
            }
            // 10.0.0.0/8（含模拟器 10.0.2.2）
            if (a == 10) {
                return true;
            }
            // 172.16.0.0/12
            if (a == 172 && b >= 16 && b <= 31) {
                return true;
            }
            // 192.168.0.0/16
            if (a == 192 && b == 168) {
                return true;
            }
            // 169.254.0.0/16 链路本地地址
            if (a == 169 && b == 254) {
                return true;
            }
            // 100.64.0.0/10 共享地址空间
            if (a == 100 && b >= 64 && b <= 127) {
                return true;
            }
            // 224.0.0.0/4 组播与 255.255.255.255 广播
            return a >= 224;
        }
        // IPv6 链路本地（fe80::/10）、唯一本地地址 ULA（fc00::/7）与组播（ff00::/8）
        if (host.contains(":")) {
            return host.startsWith("fe8") || host.startsWith("fe9")
                    || host.startsWith("fea") || host.startsWith("feb")
                    || host.startsWith("fc") || host.startsWith("fd")
                    || host.startsWith("ff");
        }
        // 本地域名后缀或无点号局域网主机名（如 my-pc / server.local）
        return host.endsWith(".local") || host.endsWith(".lan")
                || host.endsWith(".home") || host.endsWith(".internal")
                || !host.contains(".");
    }

    private static int[] parseIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < parts[i].length(); j++) {
                char c = parts[i].charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            octets[i] = value;
        }
        return octets;
    }
}
