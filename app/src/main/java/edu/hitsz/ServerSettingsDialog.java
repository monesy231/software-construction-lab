package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import edu.hitsz.network.CloudRankClient;
import edu.hitsz.network.ServerConfig;
import okhttp3.Call;

/**
 * 供 MainActivity、ScoreBoardActivity 与 BattleLobbyActivity 复用的服务端地址设置弹窗，
 * 支持动态修改 IP/端口（10.0.2.2 / 局域网 / 云服务器）并实时调用 /api/health 测试连通性。
 */
final class ServerSettingsDialog {

    private ServerSettingsDialog() {
    }

    static AlertDialog show(Activity activity, LanPermissionHelper lanPermission, Runnable onSaved) {
        ServerConfig config = new ServerConfig(activity);
        final Call[] activeTestCall = new Call[1];

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.server_settings_title)
                .setView(R.layout.dialog_server_settings)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.server_reset_default, null)
                .setPositiveButton(R.string.server_save, null)
                .show();

        EditText hostInput = dialog.findViewById(R.id.server_host_input);
        EditText httpPortInput = dialog.findViewById(R.id.server_http_port_input);
        EditText socketPortInput = dialog.findViewById(R.id.server_socket_port_input);
        Button testButton = dialog.findViewById(R.id.server_test_button);
        TextView testStatus = dialog.findViewById(R.id.server_test_status);

        hostInput.setText(config.getHost());
        httpPortInput.setText(String.valueOf(config.getHttpPort()));
        socketPortInput.setText(String.valueOf(config.getSocketPort()));

        dialog.setOnDismissListener(d -> {
            if (activeTestCall[0] != null) {
                activeTestCall[0].cancel();
                activeTestCall[0] = null;
            }
        });

        testButton.setOnClickListener(view -> {
            String host = readValidHost(hostInput);
            Integer httpPort = readValidPort(httpPortInput);
            if (host == null || httpPort == null) {
                return;
            }
            Runnable runHealthCheck = () -> {
                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) {
                    return;
                }
                if (activeTestCall[0] != null) {
                    activeTestCall[0].cancel();
                }
                testButton.setEnabled(false);
                testStatus.setText(R.string.server_testing);
                String baseUrl = ServerConfig.buildHttpBaseUrl(host, httpPort);
                activeTestCall[0] = CloudRankClient.checkHealth(baseUrl, activity.getMainExecutor(),
                        new CloudRankClient.ResultCallback<>() {
                            @Override
                            public void onSuccess(String result) {
                                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) {
                                    return;
                                }
                                testButton.setEnabled(true);
                                testStatus.setText(activity.getString(R.string.server_test_ok, result));
                            }

                            @Override
                            public void onFailure(String errorMessage) {
                                if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) {
                                    return;
                                }
                                testButton.setEnabled(true);
                                testStatus.setText(activity.getString(R.string.server_test_failed, errorMessage));
                            }
                        });
            };
            if (lanPermission != null && !lanPermission.hasPermissionForHost(host)) {
                testStatus.setText(R.string.lan_permission_requesting);
                lanPermission.runWithPermission(host, runHealthCheck, () -> {
                    if (!activity.isFinishing() && !activity.isDestroyed() && dialog.isShowing()) {
                        testButton.setEnabled(true);
                        testStatus.setText(R.string.lan_permission_denied);
                    }
                });
            } else {
                runHealthCheck.run();
            }
        });

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            hostInput.setText(ServerConfig.DEFAULT_HOST);
            httpPortInput.setText(String.valueOf(ServerConfig.DEFAULT_HTTP_PORT));
            socketPortInput.setText(String.valueOf(ServerConfig.DEFAULT_SOCKET_PORT));
            hostInput.setError(null);
            httpPortInput.setError(null);
            socketPortInput.setError(null);
            testStatus.setText("");
        });

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String host = readValidHost(hostInput);
            Integer httpPort = readValidPort(httpPortInput);
            Integer socketPort = readValidPort(socketPortInput);
            if (host == null || httpPort == null || socketPort == null) {
                return;
            }
            config.saveEndpoint(host, httpPort, socketPort);
            Toast.makeText(activity, R.string.server_saved, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            if (onSaved != null) {
                onSaved.run();
            }
        });
        return dialog;
    }

    private static String readValidHost(EditText input) {
        String raw = input.getText().toString().trim();
        String sanitized = ServerConfig.sanitizeHost(raw);
        if (raw.isEmpty() || !ServerConfig.isValidHost(sanitized)) {
            input.requestFocus();
            input.setError(input.getContext().getString(R.string.server_host_invalid));
            return null;
        }
        return sanitized;
    }

    private static Integer readValidPort(EditText input) {
        try {
            int port = Integer.parseInt(input.getText().toString().trim());
            if (ServerConfig.isValidPort(port)) {
                return port;
            }
        } catch (NumberFormatException ignored) {
            // 统一交由下方错误提示处理。
        }
        input.requestFocus();
        input.setError(input.getContext().getString(R.string.server_port_invalid));
        return null;
    }
}
