package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.network.BattleSessionHolder;
import edu.hitsz.network.BattleSocketClient;
import edu.hitsz.network.ServerConfig;

/**
 * 双人实时得分对战匹配大厅：
 * 使用原生 TCP Socket（BattleSocketClient）连接独立服务端 8888 端口，
 * 支持同难度快速匹配与指定房间号配对；收到服务端 START 广播后将活动连接交接给 GameActivity 同步开局。
 */
public class BattleLobbyActivity extends Activity {
    private final LanPermissionHelper lanPermission = new LanPermissionHelper(this);
    private ServerConfig serverConfig;
    private boolean audioEnabled;
    private TextView serverEndpointText;
    private EditText playerNameInput;
    private EditText roomInput;
    private RadioGroup difficultyGroup;
    private TextView statusText;
    private Button matchButton;
    private Button editServerButton;
    private AlertDialog settingsDialog;

    private BattleSocketClient socketClient;
    private boolean matching;
    private boolean handedOffToGame;

    static Intent newIntent(Context context, boolean audioEnabled) {
        return new Intent(context, BattleLobbyActivity.class)
                .putExtra(GameActivity.EXTRA_AUDIO_ENABLED, audioEnabled);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_battle_lobby);

        View root = findViewById(R.id.battle_lobby_root);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });

        serverConfig = new ServerConfig(this);
        audioEnabled = getIntent().getBooleanExtra(GameActivity.EXTRA_AUDIO_ENABLED, true);

        serverEndpointText = findViewById(R.id.battle_server_endpoint);
        editServerButton = findViewById(R.id.battle_edit_server);
        playerNameInput = findViewById(R.id.battle_player_name_input);
        roomInput = findViewById(R.id.battle_room_input);
        difficultyGroup = findViewById(R.id.battle_difficulty_group);
        statusText = findViewById(R.id.battle_status_text);
        matchButton = findViewById(R.id.battle_match_button);

        difficultyGroup.check(R.id.battle_difficulty_normal);
        String lastName = serverConfig.getLastPlayerName();
        if (!lastName.isEmpty()) {
            playerNameInput.setText(lastName);
        }
        refreshServerLabel();

        editServerButton.setOnClickListener(view ->
                settingsDialog = ServerSettingsDialog.show(this, lanPermission, this::refreshServerLabel));

        matchButton.setOnClickListener(view -> {
            if (matching) {
                cancelMatching(getString(R.string.battle_status_idle));
            } else {
                startMatching();
            }
        });

        findViewById(R.id.battle_back_button).setOnClickListener(view -> finish());
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (lanPermission.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onDestroy() {
        lanPermission.clear();
        if (settingsDialog != null) {
            settingsDialog.dismiss();
            settingsDialog = null;
        }
        if (!handedOffToGame && socketClient != null) {
            socketClient.setListener(null);
            socketClient.disconnect();
            socketClient = null;
        }
        super.onDestroy();
    }

    private void refreshServerLabel() {
        serverEndpointText.setText(getString(R.string.server_socket_summary,
                serverConfig.getHost(), serverConfig.getSocketPort()));
    }

    private GameDifficulty selectedDifficulty() {
        int checked = difficultyGroup.getCheckedRadioButtonId();
        if (checked == R.id.battle_difficulty_easy) {
            return GameDifficulty.EASY;
        }
        if (checked == R.id.battle_difficulty_hard) {
            return GameDifficulty.HARD;
        }
        return GameDifficulty.NORMAL;
    }

    private void startMatching() {
        String playerName = playerNameInput.getText().toString().trim();
        if (playerName.isEmpty() || playerName.codePoints().allMatch(
                ch -> Character.isWhitespace(ch) || Character.isSpaceChar(ch))) {
            playerNameInput.requestFocus();
            playerNameInput.setError(getString(R.string.ranking_name_required));
            return;
        }
        serverConfig.saveLastPlayerName(playerName);
        String roomId = roomInput.getText().toString().trim();
        GameDifficulty difficulty = selectedDifficulty();
        String host = serverConfig.getHost();
        int port = serverConfig.getSocketPort();

        if (!lanPermission.hasPermissionForHost(host)) {
            statusText.setText(R.string.lan_permission_requesting);
            lanPermission.runWithPermission(host,
                    () -> connectBattleServer(host, port, playerName, difficulty, roomId),
                    () -> {
                        if (!isFinishing() && !isDestroyed()) {
                            statusText.setText(R.string.lan_permission_denied);
                        }
                    });
            return;
        }
        connectBattleServer(host, port, playerName, difficulty, roomId);
    }

    private void connectBattleServer(String host, int port, String playerName,
                                     GameDifficulty difficulty, String roomId) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        // 清理上一次残留会话，重新建立 TCP 长连接。
        BattleSessionHolder.getInstance().clearSession();
        setMatchingState(true);
        statusText.setText(getString(R.string.battle_status_connecting, host, port));

        BattleSocketClient client = new BattleSocketClient(getMainExecutor(), new BattleSocketClient.Listener() {
            @Override
            public void onWaiting(String assignedRoom, GameDifficulty assignedDiff, String message) {
                if (isFinishing() || isDestroyed() || !matching) {
                    return;
                }
                statusText.setText(message);
            }

            @Override
            public void onMatchStart(String assignedRoom, GameDifficulty assignedDiff,
                                     String selfName, String opponentName) {
                if (isFinishing() || isDestroyed() || !matching) {
                    return;
                }
                statusText.setText(getString(R.string.battle_status_matched, assignedRoom, opponentName));
                handedOffToGame = true;
                matching = false;
                BattleSessionHolder.getInstance().startSession(
                        socketClient, assignedRoom, assignedDiff, selfName, opponentName);
                startActivity(GameActivity.newBattleIntent(BattleLobbyActivity.this, assignedDiff, audioEnabled));
                finish();
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                cancelMatching(message);
            }

            @Override
            public void onDisconnected(String reason) {
                if (isFinishing() || isDestroyed() || handedOffToGame) {
                    return;
                }
                cancelMatching(getString(R.string.battle_status_disconnected, reason));
            }
        });
        socketClient = client;
        client.connectAndJoin(host, port, playerName, difficulty, roomId);
    }

    private void cancelMatching(String message) {
        if (socketClient != null) {
            socketClient.setListener(null);
            socketClient.disconnect();
            socketClient = null;
        }
        setMatchingState(false);
        statusText.setText(message);
    }

    private void setMatchingState(boolean active) {
        matching = active;
        matchButton.setText(active ? R.string.battle_cancel_match : R.string.battle_start_match);
        playerNameInput.setEnabled(!active);
        roomInput.setEnabled(!active);
        editServerButton.setEnabled(!active);
        for (int i = 0; i < difficultyGroup.getChildCount(); i++) {
            difficultyGroup.getChildAt(i).setEnabled(!active);
        }
    }
}
