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

    /** 无需申请时立即执行。需要授权时暂存两种处理方式，等系统返回结果。 */
    void runWithPermission(String host, Runnable onGranted, Runnable onDenied) {
        if (LocalNetworkPermission.hasPermissionForHost(activity, host)) {
            onGranted.run();
            return;
        }
        pendingOnGranted = onGranted;
        pendingOnDenied = onDenied;
        LocalNetworkPermission.request(activity);
    }

    /** 仅处理局域网权限请求，其他权限结果交回 Activity。 */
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

    /** 页面销毁时丢弃待执行的操作，避免权限结果返回后更新旧页面。 */
    void clear() {
        pendingOnGranted = null;
        pendingOnDenied = null;
    }
}
