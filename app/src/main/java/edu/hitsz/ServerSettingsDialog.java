package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;

import edu.hitsz.network.CloudRankClient;
import edu.hitsz.network.ServerConfig;
import okhttp3.Call;

/** 供主菜单、排行榜和对战大厅复用，同时检查 HTTP 云榜接口与对战 TCP 端口。 */
final class ServerSettingsDialog {
    private static final int SOCKET_CONNECT_TIMEOUT_MS = 4_000;
    private static final int CONNECTION_TEST_TIMEOUT_MS = 8_000;

    private ServerSettingsDialog() {
    }

    static AlertDialog show(Activity activity, LanPermissionHelper lanPermission, Runnable onSaved) {
        ServerConfig config = new ServerConfig(activity);
        ConnectionTest[] activeTest = new ConnectionTest[1];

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

        Runnable cancelActiveTest = () -> {
            if (activeTest[0] != null) {
                activeTest[0].cancel();
                activeTest[0] = null;
            }
        };
        dialog.setOnDismissListener(d -> cancelActiveTest.run());

        TextWatcher endpointWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // 地址或端口变动后取消旧探测，结果只对应当前填写的设置。
                cancelActiveTest.run();
                testStatus.setText("");
                testButton.setEnabled(true);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        };
        hostInput.addTextChangedListener(endpointWatcher);
        httpPortInput.addTextChangedListener(endpointWatcher);
        socketPortInput.addTextChangedListener(endpointWatcher);

        // 使用表单中的地址测试连接，用户无需先保存设置。
        testButton.setOnClickListener(view -> {
            String host = readValidHost(hostInput);
            Integer httpPort = readValidPort(httpPortInput);
            Integer socketPort = readValidPort(socketPortInput);
            if (host == null || httpPort == null || socketPort == null) {
                return;
            }
            cancelActiveTest.run();
            ConnectionTest test = new ConnectionTest(
                    activity, dialog, testButton, testStatus, host, httpPort, socketPort);
            activeTest[0] = test;
            testButton.setEnabled(false);
            if (lanPermission != null && !lanPermission.hasPermissionForHost(host)) {
                testStatus.setText(R.string.lan_permission_requesting);
                lanPermission.runWithPermission(host, test::start, () -> {
                    if (test.isActive()) {
                        test.cancel();
                        testButton.setEnabled(true);
                        testStatus.setText(R.string.lan_permission_denied);
                    }
                });
            } else {
                test.start();
            }
        });

        // 恢复默认值只回填表单，点击保存后才会生效。
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            hostInput.setText(ServerConfig.DEFAULT_HOST);
            httpPortInput.setText(String.valueOf(ServerConfig.DEFAULT_HTTP_PORT));
            socketPortInput.setText(String.valueOf(ServerConfig.DEFAULT_SOCKET_PORT));
            hostInput.setError(null);
            httpPortInput.setError(null);
            socketPortInput.setError(null);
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
        String host = ServerConfig.parseHost(input.getText().toString());
        if (host == null) {
            input.requestFocus();
            input.setError(input.getContext().getString(R.string.server_host_invalid));
        }
        return host;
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

    /** 并行请求 HTTP 的 /api/health 并尝试建立对战 TCP 连接，分别报告结果。 */
    private static final class ConnectionTest {
        private final Activity activity;
        private final AlertDialog dialog;
        private final Button button;
        private final TextView status;
        private final String host;
        private final int httpPort;
        private final int socketPort;
        private final Socket tcpSocket = new Socket();
        private final Runnable timeout = this::onTimeout;

        private Call httpCall;
        private boolean cancelled;
        private String httpStatus;
        private String socketStatus;

        ConnectionTest(Activity activity, AlertDialog dialog, Button button, TextView status,
                       String host, int httpPort, int socketPort) {
            this.activity = activity;
            this.dialog = dialog;
            this.button = button;
            this.status = status;
            this.host = host;
            this.httpPort = httpPort;
            this.socketPort = socketPort;
        }

        boolean isActive() {
            return !cancelled && dialog.isShowing() && !activity.isFinishing() && !activity.isDestroyed();
        }

        void start() {
            if (!isActive()) {
                return;
            }
            status.setText(R.string.server_testing);
            status.postDelayed(timeout, CONNECTION_TEST_TIMEOUT_MS);
            String baseUrl = ServerConfig.buildHttpBaseUrl(host, httpPort);
            httpCall = CloudRankClient.checkHealth(baseUrl, activity.getMainExecutor(),
                    new CloudRankClient.ResultCallback<>() {
                        @Override
                        public void onSuccess(String ignored) {
                            setHttpStatus(null);
                        }

                        @Override
                        public void onFailure(String errorMessage) {
                            setHttpStatus(errorMessage);
                        }
                    });
            new Thread(this::probeSocket, "BattlePortCheck").start();
        }

        private void probeSocket() {
            int socketError = 0;
            // 只尝试建立 TCP 连接，随后立即关闭，不发报文也不加入对战房间。
            try (Socket socket = tcpSocket) {
                socket.connect(new InetSocketAddress(host, socketPort), SOCKET_CONNECT_TIMEOUT_MS);
            } catch (SocketTimeoutException timeout) {
                socketError = R.string.server_test_timeout;
            } catch (IOException failure) {
                socketError = R.string.server_test_tcp_failed;
            }
            int result = socketError;
            activity.getMainExecutor().execute(() ->
                    setSocketStatus(result == 0 ? null : activity.getString(result)));
        }

        private void setHttpStatus(String failure) {
            if (isActive() && httpStatus == null) {
                httpStatus = failure == null
                        ? activity.getString(R.string.server_test_http_ok, httpPort)
                        : activity.getString(R.string.server_test_http_failed, httpPort, failure);
                showResultIfComplete();
            }
        }

        private void setSocketStatus(String failure) {
            if (isActive() && socketStatus == null) {
                socketStatus = failure == null
                        ? activity.getString(R.string.server_test_socket_ok, socketPort)
                        : activity.getString(R.string.server_test_socket_failed, socketPort, failure);
                showResultIfComplete();
            }
        }

        private void showResultIfComplete() {
            if (httpStatus != null && socketStatus != null) {
                status.removeCallbacks(timeout);
                status.setText(activity.getString(R.string.server_test_result, httpStatus, socketStatus));
                button.setEnabled(true);
            }
        }

        /** 总超时只标记尚未返回的检查，保留已经取得的结果。 */
        private void onTimeout() {
            String failure = activity.getString(R.string.server_test_timeout);
            setHttpStatus(failure);
            setSocketStatus(failure);
            cancel();
        }

        /** 关闭弹窗或修改地址后，取消 HTTP 请求并关闭正在连接的 Socket。 */
        void cancel() {
            cancelled = true;
            status.removeCallbacks(timeout);
            if (httpCall != null) {
                httpCall.cancel();
            }
            try {
                tcpSocket.close();
            } catch (IOException ignored) {
                // 关闭失败时探测已作废，不再更新弹窗。
            }
        }
    }
}
