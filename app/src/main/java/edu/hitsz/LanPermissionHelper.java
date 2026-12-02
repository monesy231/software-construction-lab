package edu.hitsz;

import android.app.Activity;

import edu.hitsz.network.LocalNetworkPermission;

/**
 * Activity 共用的 Android 17 局域网访问权限协调器：
 * 访问局域网主机前自动校验权限，缺失时发起运行时申请并在回调后继续或走降级分支。
 */
final class LanPermissionHelper {
    private final Activity activity;
    private Runnable pendingOnGranted;
    private Runnable pendingOnDenied;

    LanPermissionHelper(Activity activity) {
        this.activity = activity;
    }

    boolean hasPermissionForHost(String host) {
        return LocalNetworkPermission.hasPermissionForHost(activity, host);
    }

    void runWithPermission(String host, Runnable onGranted, Runnable onDenied) {
        if (LocalNetworkPermission.hasPermissionForHost(activity, host)) {
            onGranted.run();
            return;
        }
        pendingOnGranted = onGranted;
        pendingOnDenied = onDenied;
        LocalNetworkPermission.request(activity);
    }

    boolean onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != LocalNetworkPermission.REQUEST_CODE) {
            return false;
        }
        Runnable granted = pendingOnGranted;
        Runnable denied = pendingOnDenied;
        pendingOnGranted = null;
        pendingOnDenied = null;
        if (LocalNetworkPermission.isGrantedResult(requestCode, permissions, grantResults)) {
            if (granted != null) {
                granted.run();
            }
        } else if (denied != null) {
            denied.run();
        }
        return true;
    }

    void clear() {
        pendingOnGranted = null;
        pendingOnDenied = null;
    }
}
