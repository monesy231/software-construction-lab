package edu.hitsz;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Switch;

import edu.hitsz.application.GameDifficulty;

/** 应用入口菜单：SharedPreferences 持久化音频开关，通过 Intent 启动 GameActivity 或 ScoreBoardActivity。 */
public class MainActivity extends Activity {
    private static final String SETTINGS = "game_settings";
    private static final String AUDIO_ENABLED = "audio_enabled";

    private Switch audioSwitch;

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

        // 三个按钮共用同一个跳转方法，各自传入对应的难度。
        findViewById(R.id.start_easy).setOnClickListener(view -> startGame(GameDifficulty.EASY));
        findViewById(R.id.start_normal).setOnClickListener(view -> startGame(GameDifficulty.NORMAL));
        findViewById(R.id.start_hard).setOnClickListener(view -> startGame(GameDifficulty.HARD));
        // 从菜单打开排行榜时先显示简单榜，玩家可在榜内切换难度。
        findViewById(R.id.open_rankings).setOnClickListener(view ->
                startActivity(ScoreBoardActivity.newIntent(this, GameDifficulty.EASY)));
    }

    private void startGame(GameDifficulty difficulty) {
        // 通过 Intent 把本局难度和当前音频设置交给游戏页面。
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty.name());
        intent.putExtra(GameActivity.EXTRA_AUDIO_ENABLED, audioSwitch.isChecked());
        startActivity(intent);
    }
}
