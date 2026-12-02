package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.function.IntConsumer;

import edu.hitsz.application.EasyGame;
import edu.hitsz.application.Game;
import edu.hitsz.application.GameDifficulty;
import edu.hitsz.application.HardGame;
import edu.hitsz.application.NormalGame;
import edu.hitsz.music.MusicManager;

/** 接收 MainActivity 传入的难度与音频开关，托管对应 Game 场景、MusicManager 及主线程结算并流转至 ScoreBoardActivity。 */
public class GameActivity extends Activity {
    static final String EXTRA_DIFFICULTY = "edu.hitsz.extra.DIFFICULTY";
    static final String EXTRA_AUDIO_ENABLED = "edu.hitsz.extra.AUDIO_ENABLED";
    private static final String TAG = "GameActivity";
    private static final String STATE_RESULT_SCORE = "result_score";
    private static final String STATE_RESULT_TIME = "result_time";
    private static final String STATE_RESULT_NAME = "result_name";
    private static final String STATE_RESULT_SAVED = "result_saved";
    private static final String STATE_RESULT_ROUND = "result_round";
    private static final int MSG_GAME_OVER = 1;

    private Handler mainHandler;
    private GameDifficulty difficulty;
    private Game game;
    private MusicManager musicManager;
    private AlertDialog resultDialog;
    private ScoreEntry resultEntry;
    private boolean resumed;
    private boolean resultSaved;
    // resultScore 为 null 时本局还没有结算，重建页面后也用它判断是否继续游戏。
    private Integer resultScore;
    private long resultTime;
    private String draftName;
    private String resultRound;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        difficulty = GameDifficulty.fromName(getIntent().getStringExtra(EXTRA_DIFFICULTY));
        // 页面因配置变化重建时，恢复成绩、结算时间、昵称草稿和本局编号。
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_RESULT_SCORE)) {
            resultScore = savedInstanceState.getInt(STATE_RESULT_SCORE);
            resultTime = savedInstanceState.getLong(STATE_RESULT_TIME);
            draftName = savedInstanceState.getString(STATE_RESULT_NAME);
            resultSaved = savedInstanceState.getBoolean(STATE_RESULT_SAVED);
            resultRound = savedInstanceState.getString(STATE_RESULT_ROUND);
        }
        boolean audioEnabled = getIntent().getBooleanExtra(EXTRA_AUDIO_ENABLED, true);
        musicManager = new MusicManager(this, audioEnabled);
        Handler resultHandler = new GameHandler(this);
        mainHandler = resultHandler;
        // Game.checkResultAction() 在子线程回调此处，通过 obtainMessage(what, arg1=分数, obj=时间戳) 切回主线程 GameHandler。
        IntConsumer onGameOver = score -> resultHandler
                .obtainMessage(MSG_GAME_OVER, score, 0, System.currentTimeMillis())
                .sendToTarget();

        // 依据 Intent 难度创建 EasyGame/NormalGame/HardGame 并铺满窗口，生命周期交由下方 onResume/onPause 同步。
        game = switch (difficulty) {
            case EASY -> new EasyGame(this, musicManager, onGameOver);
            case NORMAL -> new NormalGame(this, musicManager, onGameOver);
            case HARD -> new HardGame(this, musicManager, onGameOver);
        };
        setContentView(game);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // 已结束的对局继续显示结算，进行中的对局才恢复循环。
        if (resultScore == null) {
            game.resumeGame();
        }
        showPendingResult();
    }

    @Override
    protected void onPause() {
        resumed = false;
        // 离开前台时暂停游戏循环，配乐由游戏生命周期一并管理。
        game.pauseGame();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (resultScore != null) {
            // 弹窗打开时直接保存输入框里的最新昵称。
            outState.putInt(STATE_RESULT_SCORE, resultScore);
            outState.putLong(STATE_RESULT_TIME, resultTime);
            outState.putString(STATE_RESULT_NAME, resultEntry == null
                    ? draftName : resultEntry.name.getText().toString());
            outState.putBoolean(STATE_RESULT_SAVED, resultSaved);
            outState.putString(STATE_RESULT_ROUND, resultRound);
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        // 销毁页面时清理待处理消息，关闭结算弹窗并释放音频资源。
        mainHandler.removeCallbacksAndMessages(null);
        if (resultDialog != null) {
            resultDialog.setOnCancelListener(null);
            resultDialog.dismiss();
            resultDialog = null;
        }
        musicManager.release();
        super.onDestroy();
    }

    private void showPendingResult() {
        if (!resumed || resultScore == null || isFinishing() || isDestroyed()) {
            return;
        }
        // 保存成功后打开本局对应的难度榜，返回时直接回到菜单。
        if (resultSaved) {
            startActivity(ScoreBoardActivity.newIntent(this, difficulty));
            finish();
            return;
        }
        if (resultDialog != null && resultDialog.isShowing()) {
            return;
        }

        resultDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.result_title)
                .setMessage(getString(R.string.result_message, difficulty.getDisplayName(), resultScore))
                .setView(R.layout.dialog_score_entry)
                .setNegativeButton(R.string.return_to_menu, (dialog, which) -> finish())
                // 清除结算后重建页面，沿用 Intent 中的难度和音频设置。
                .setNeutralButton(R.string.play_again, (dialog, which) -> {
                    resultScore = null;
                    recreate();
                })
                .setPositiveButton(R.string.save_result, null)
                .setOnCancelListener(dialog -> finish())
                .show();
        // 结算与手动添加共用表单。结算分数由游戏提供，只让玩家填写昵称。
        resultEntry = new ScoreEntry(resultDialog, false);
        resultEntry.name.setText(draftName);
        // 接管保存按钮，校验失败时保留弹窗和已输入的内容。
        resultDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> saveResult());
    }

    private void saveResult() {
        String playerName = resultEntry.readName();
        if (playerName == null) {
            return;
        }
        // 固定本局快照后交由 ScoreStorage 后台单线程写入 SQLiteScoreDao，完成后回到主线程打开排行榜。
        GameDifficulty selected = difficulty;
        int score = resultScore;
        long playedAt = resultTime;
        String round = resultRound;
        setSavePending(true);
        ScoreStorage.run(this, dao -> {
            dao.add(selected, playerName, score, playedAt, round);
            return null;
        }).whenCompleteAsync((unused, failure) -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (failure != null) {
                Log.e(TAG, "Could not save game result", failure);
                // 保留弹窗和昵称，恢复按钮供玩家重试。
                setSavePending(false);
                resultEntry.name.setError(getString(R.string.ranking_save_failed));
                return;
            }
            resultSaved = true;
            showPendingResult();
        }, getMainExecutor());
    }

    private void setSavePending(boolean pending) {
        // 写入期间暂时锁定输入和按钮，避免重复保存或提前离开结算。
        resultEntry.name.setEnabled(!pending);
        resultDialog.setCancelable(!pending);
        resultDialog.setCanceledOnTouchOutside(!pending);
        resultDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!pending);
        resultDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!pending);
        resultDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(!pending);
    }

    /** 主线程 Handler 接收子线程结算消息；static 内部类 + WeakReference 防止持有 Activity 引发内存泄漏。 */
    private static final class GameHandler extends Handler {
        private final WeakReference<GameActivity> activityRef;

        GameHandler(GameActivity activity) {
            super(Looper.getMainLooper());
            this.activityRef = new WeakReference<>(activity);
        }

        @Override
        public void handleMessage(Message msg) {
            GameActivity activity = activityRef.get();
            if (activity == null || msg.what != MSG_GAME_OVER) {
                return;
            }
            activity.resultScore = msg.arg1;
            activity.resultTime = (Long) msg.obj;
            // 生成本局唯一 UUID，配合数据库 round_id UNIQUE 约束防止重复入榜，重建页面后沿用。
            activity.resultRound = UUID.randomUUID().toString();
            activity.showPendingResult();
        }
    }
}
