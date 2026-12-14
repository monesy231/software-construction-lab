package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Switch;

import edu.hitsz.application.GameDifficulty;

/** 应用入口菜单：SharedPreferences 持久化音频开关，跳转单机游戏、双人实时对战、本地/云端排行榜及服务器设置。 */
public class MainActivity extends Activity {
    private static final String SETTINGS = "game_settings";
    private static final String AUDIO_ENABLED = "audio_enabled";

    private final LanPermissionHelper lanPermission = new LanPermissionHelper(this);
    private Switch audioSwitch;
    private AlertDialog settingsDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // 给系统栏和屏幕缺口留出空间，避免遮住菜单控件。
        View menu = findViewById(R.id.difficulty_menu);
        menu.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });

        // 从应用私有设置恢复音频开关，并保存每次切换。
        SharedPreferences settings = getSharedPreferences(SETTINGS, MODE_PRIVATE);
        audioSwitch = findViewById(R.id.audio_switch);
        audioSwitch.setChecked(settings.getBoolean(AUDIO_ENABLED, true));
        audioSwitch.setOnCheckedChangeListener((button, checked) ->
                settings.edit().putBoolean(AUDIO_ENABLED, checked).apply());

        // 三个单机按钮共用同一个跳转方法，各自传入对应的难度。
        findViewById(R.id.start_easy).setOnClickListener(view -> startGame(GameDifficulty.EASY));
        findViewById(R.id.start_normal).setOnClickListener(view -> startGame(GameDifficulty.NORMAL));
        findViewById(R.id.start_hard).setOnClickListener(view -> startGame(GameDifficulty.HARD));
        // 进入双人实时得分对战匹配大厅。
        findViewById(R.id.start_battle).setOnClickListener(view ->
                startActivity(BattleLobbyActivity.newIntent(this, audioSwitch.isChecked())));
        // 从菜单打开排行榜（支持本地榜与云端全服榜切换）。
        findViewById(R.id.open_rankings).setOnClickListener(view ->
                startActivity(ScoreBoardActivity.newIntent(this, GameDifficulty.EASY)));
        // 打开服务端 IP/端口配置弹窗。
        findViewById(R.id.open_server_settings).setOnClickListener(view ->
                settingsDialog = ServerSettingsDialog.show(this, lanPermission, null));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (lanPermission.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    /** 页面销毁时清理权限回调并关闭服务器设置弹窗，避免窗口泄漏。 */
    @Override
    protected void onDestroy() {
        lanPermission.clear();
        if (settingsDialog != null) {
            settingsDialog.dismiss();
            settingsDialog = null;
        }
        super.onDestroy();
    }

    private void startGame(GameDifficulty difficulty) {
        // 通过 Intent 把本局难度和当前音频设置交给游戏页面。
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty.name());
        intent.putExtra(GameActivity.EXTRA_AUDIO_ENABLED, audioSwitch.isChecked());
        startActivity(intent);
    }
}
