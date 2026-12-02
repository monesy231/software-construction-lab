package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.function.IntConsumer;

import edu.hitsz.application.EasyGame;
import edu.hitsz.application.Game;
import edu.hitsz.application.GameDifficulty;
import edu.hitsz.application.HardGame;
import edu.hitsz.application.NormalGame;
import edu.hitsz.music.MusicManager;
import edu.hitsz.network.BattleMessage;
import edu.hitsz.network.BattleSessionHolder;
import edu.hitsz.network.BattleSocketClient;
import edu.hitsz.network.CloudRankClient;
import edu.hitsz.network.CloudRankItem;
import edu.hitsz.network.ServerConfig;
import okhttp3.Call;

/**
 * 游戏主界面：
 * - 单机模式：托管对应难度 Game、MusicManager 与主线程结算，支持本地 SQLite 存档并同步上传云端全服排行榜；
 * - 双人实时对战模式：复用 BattleSessionHolder 中的 TCP Socket 长连接，实时同步双方得分与生命状态，
 *   待双方阵亡后展示服务端裁决的最终胜负并支持一键上传成绩至云端。
 */
public class GameActivity extends Activity {
    static final String EXTRA_DIFFICULTY = "edu.hitsz.extra.DIFFICULTY";
    static final String EXTRA_AUDIO_ENABLED = "edu.hitsz.extra.AUDIO_ENABLED";
    static final String EXTRA_BATTLE_MODE = "edu.hitsz.extra.BATTLE_MODE";

    private static final String TAG = "GameActivity";
    private static final String STATE_RESULT_SCORE = "result_score";
    private static final String STATE_RESULT_TIME = "result_time";
    private static final String STATE_RESULT_NAME = "result_name";
    private static final String STATE_RESULT_SAVED = "result_saved";
    private static final String STATE_RESULT_ROUND = "result_round";
    private static final int MSG_GAME_OVER = 1;

    private final LanPermissionHelper lanPermission = new LanPermissionHelper(this);
    private Handler mainHandler;
    private ServerConfig serverConfig;
    private GameDifficulty difficulty;
    private boolean audioEnabled;
    private boolean battleMode;
    private Game game;
    private MusicManager musicManager;

    private AlertDialog resultDialog;
    private AlertDialog waitingDialog;
    private AlertDialog confirmExitDialog;
    private ScoreEntry resultEntry;
    private Call activeUploadCall;

    private boolean resumed;
    private boolean resultSaved;
    private boolean openCloudAfterSave;
    // resultScore 为 null 时本局还没有结束，重建页面后也用它判断是否继续游戏。
    private Integer resultScore;
    private long resultTime;
    private String draftName;
    private String resultRound;

    // 双人实时对战状态。
    private String battleRoomId;
    private String battleSelfName;
    private String opponentName;
    private int opponentScore;
    private int opponentHp = 250;
    private boolean notifiedOpponentDead;
    private boolean battleSettled;
    private boolean leavingBattle;
    private BattleMessage battleResult;
    private String battleDisconnectReason;
    private BattleSocketClient.Listener battleListener;
    private OnBackInvokedCallback backInvokedCallback;

    static Intent newBattleIntent(Context context, GameDifficulty difficulty, boolean audioEnabled) {
        return new Intent(context, GameActivity.class)
                .putExtra(EXTRA_DIFFICULTY, difficulty.name())
                .putExtra(EXTRA_AUDIO_ENABLED, audioEnabled)
                .putExtra(EXTRA_BATTLE_MODE, true);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        serverConfig = new ServerConfig(this);
        battleMode = getIntent().getBooleanExtra(EXTRA_BATTLE_MODE, false);
        audioEnabled = getIntent().getBooleanExtra(EXTRA_AUDIO_ENABLED, true);

        if (battleMode) {
            BattleSessionHolder holder = BattleSessionHolder.getInstance();
            if (!holder.hasActiveSession()) {
                finish();
                return;
            }
            difficulty = holder.getDifficulty();
            battleRoomId = holder.getRoomId();
            battleSelfName = holder.getSelfName();
            opponentName = holder.getOpponentName();
            opponentScore = holder.getOpponentScore();
            opponentHp = holder.getOpponentHp();
        } else {
            difficulty = GameDifficulty.fromName(getIntent().getStringExtra(EXTRA_DIFFICULTY));
            if (savedInstanceState != null && savedInstanceState.containsKey(STATE_RESULT_SCORE)) {
                resultScore = savedInstanceState.getInt(STATE_RESULT_SCORE);
                resultTime = savedInstanceState.getLong(STATE_RESULT_TIME);
                draftName = savedInstanceState.getString(STATE_RESULT_NAME);
                resultSaved = savedInstanceState.getBoolean(STATE_RESULT_SAVED);
                resultRound = savedInstanceState.getString(STATE_RESULT_ROUND);
            } else {
                draftName = serverConfig.getLastPlayerName();
            }
        }

        musicManager = new MusicManager(this, audioEnabled);
        Handler resultHandler = new GameHandler(this);
        mainHandler = resultHandler;
        // Game.checkResultAction() 在子线程回调此处，通过 obtainMessage(what, arg1=分数, obj=时间戳) 切回主线程 GameHandler。
        IntConsumer onGameOver = score -> resultHandler
                .obtainMessage(MSG_GAME_OVER, score, 0, System.currentTimeMillis())
                .sendToTarget();

        game = switch (difficulty) {
            case EASY -> new EasyGame(this, musicManager, onGameOver);
            case NORMAL -> new NormalGame(this, musicManager, onGameOver);
            case HARD -> new HardGame(this, musicManager, onGameOver);
        };

        if (battleMode) {
            initBattleConnection();
            registerBattleBackCallback();
        }
        setContentView(game);
    }

    private void initBattleConnection() {
        BattleSessionHolder holder = BattleSessionHolder.getInstance();
        game.enableBattleMode(opponentName, (score, hp) -> holder.sendState(score, hp, true));

        battleListener = new BattleSocketClient.Listener() {
            @Override
            public void onOpponentState(String oppName, int oppScore, int oppHp,
                                        boolean oppAlive, boolean disconnected, String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                opponentName = oppName;
                opponentScore = oppScore;
                opponentHp = oppHp;
                game.updateOpponentState(oppName, oppScore, oppHp, oppAlive, disconnected);
                if (!oppAlive && !notifiedOpponentDead && !battleSettled) {
                    notifiedOpponentDead = true;
                    String tip = disconnected
                            ? getString(R.string.battle_opponent_disconnected_toast)
                            : getString(R.string.battle_opponent_dead_toast, oppName, oppScore);
                    Toast.makeText(GameActivity.this, tip, Toast.LENGTH_SHORT).show();
                }
                refreshBattleWaitingDialog();
            }

            @Override
            public void onWaitingOpponentFinish(int selfScore, String oppName,
                                                int oppScore, int oppHp) {
                if (isFinishing() || isDestroyed() || battleSettled) {
                    return;
                }
                opponentName = oppName;
                opponentScore = oppScore;
                opponentHp = oppHp;
                game.updateOpponentState(oppName, oppScore, oppHp, true, false);
                showOrUpdateBattleWaitingDialog();
            }

            @Override
            public void onBattleOver(BattleMessage result) {
                if (isFinishing() || isDestroyed() || battleSettled) {
                    return;
                }
                battleSettled = true;
                battleResult = result;
                if (result.selfScore != null) {
                    resultScore = result.selfScore;
                } else if (resultScore == null) {
                    resultScore = game.getCurrentScore();
                }
                if (result.opponentScore != null) {
                    opponentScore = result.opponentScore;
                }
                if (result.opponentName != null && !result.opponentName.isBlank()) {
                    opponentName = result.opponentName;
                }
                if (resultRound == null) {
                    resultRound = UUID.randomUUID().toString();
                }
                if (resultTime <= 0) {
                    resultTime = System.currentTimeMillis();
                }
                BattleSessionHolder.getInstance().clearSession();
                dismissDialogQuietly(waitingDialog);
                waitingDialog = null;
                dismissDialogQuietly(confirmExitDialog);
                confirmExitDialog = null;

                game.updateOpponentState(opponentName, opponentScore, 0, false,
                        "OPPONENT_DISCONNECTED".equals(result.reason));
                game.setBattleFinalOverlay(resolveBattleTitle(result.result),
                        "我方: " + resultScore + "  |  对手: " + opponentScore);
                showBattleSettlementIfReady();
            }

            @Override
            public void onDisconnected(String reason) {
                if (isFinishing() || isDestroyed() || battleSettled || leavingBattle) {
                    return;
                }
                battleDisconnectReason = reason;
                BattleSessionHolder.getInstance().clearSession();
                game.pauseGame();
                dismissDialogQuietly(waitingDialog);
                waitingDialog = null;
                showBattleDisconnectedIfReady();
            }
        };
        holder.attachListener(battleListener);
    }

    private void registerBattleBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = this::handleBattleBackRequest;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (battleMode && keyCode == KeyEvent.KEYCODE_BACK
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            handleBattleBackRequest();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void handleBattleBackRequest() {
        if (!battleMode || battleSettled || battleDisconnectReason != null) {
            finish();
            return;
        }
        if (confirmExitDialog != null && confirmExitDialog.isShowing()) {
            return;
        }
        confirmExitDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.battle_exit_confirm_title)
                .setMessage(R.string.battle_exit_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.battle_exit_confirm_positive, (dialog, which) -> {
                    leavingBattle = true;
                    BattleSessionHolder.getInstance().clearSession();
                    finish();
                })
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (resultScore == null && !battleSettled && battleDisconnectReason == null) {
            game.resumeGame();
        }
        if (battleMode) {
            if (battleSettled) {
                showBattleSettlementIfReady();
            } else if (battleDisconnectReason != null) {
                showBattleDisconnectedIfReady();
            } else if (resultScore != null) {
                showOrUpdateBattleWaitingDialog();
            }
        } else {
            showPendingResult();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        game.pauseGame();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (!battleMode && resultScore != null) {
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
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (lanPermission.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onDestroy() {
        lanPermission.clear();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            backInvokedCallback = null;
        }
        if (activeUploadCall != null) {
            activeUploadCall.cancel();
            activeUploadCall = null;
        }
        if (battleMode) {
            BattleSessionHolder holder = BattleSessionHolder.getInstance();
            holder.detachListener(battleListener);
            if (isFinishing()) {
                holder.clearSession();
            }
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        dismissDialogQuietly(resultDialog);
        resultDialog = null;
        dismissDialogQuietly(waitingDialog);
        waitingDialog = null;
        dismissDialogQuietly(confirmExitDialog);
        confirmExitDialog = null;
        if (musicManager != null) {
            musicManager.release();
        }
        super.onDestroy();
    }

    private void onLocalGameOver(int score, long endedAt) {
        resultScore = score;
        resultTime = endedAt;
        resultRound = UUID.randomUUID().toString();
        if (battleMode) {
            // 对战模式下立即上报 DEAD + 最终得分，由服务端判定等待或双方同步结算。
            BattleSessionHolder.getInstance().sendDead(score);
            if (battleSettled) {
                showBattleSettlementIfReady();
            } else {
                showOrUpdateBattleWaitingDialog();
            }
        } else {
            showPendingResult();
        }
    }

    private void showOrUpdateBattleWaitingDialog() {
        if (!resumed || battleSettled || resultScore == null || isFinishing() || isDestroyed()) {
            return;
        }
        String message = getString(R.string.battle_waiting_message,
                battleRoomId, difficulty.getDisplayName(), resultScore,
                opponentName, opponentScore, opponentHp);
        if (waitingDialog != null && waitingDialog.isShowing()) {
            waitingDialog.setMessage(message);
            return;
        }
        waitingDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.battle_waiting_title)
                .setMessage(message)
                .setCancelable(false)
                .setNegativeButton(R.string.battle_waiting_leave, (dialog, which) -> {
                    leavingBattle = true;
                    BattleSessionHolder.getInstance().clearSession();
                    finish();
                })
                .show();
    }

    private void refreshBattleWaitingDialog() {
        if (waitingDialog != null && waitingDialog.isShowing() && resultScore != null && !battleSettled) {
            waitingDialog.setMessage(getString(R.string.battle_waiting_message,
                    battleRoomId, difficulty.getDisplayName(), resultScore,
                    opponentName, opponentScore, opponentHp));
        }
    }

    private void showBattleSettlementIfReady() {
        if (!resumed || !battleSettled || battleResult == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (resultSaved) {
            startActivity(ScoreBoardActivity.newIntent(this, difficulty, openCloudAfterSave));
            finish();
            return;
        }
        if (resultDialog != null && resultDialog.isShowing()) {
            return;
        }
        int myScore = resultScore != null ? resultScore : 0;
        String extraNote = "OPPONENT_DISCONNECTED".equals(battleResult.reason)
                ? getString(R.string.battle_result_opponent_left) : "";
        String message = getString(R.string.battle_result_message,
                battleRoomId,
                difficulty.getDisplayName(),
                battleSelfName,
                myScore,
                opponentName,
                opponentScore,
                extraNote);

        resultDialog = new AlertDialog.Builder(this)
                .setTitle(resolveBattleTitle(battleResult.result))
                .setMessage(message)
                .setCancelable(false)
                .setNegativeButton(R.string.return_to_menu, (dialog, which) -> finish())
                .setNeutralButton(R.string.battle_play_again, (dialog, which) -> {
                    startActivity(BattleLobbyActivity.newIntent(this, audioEnabled));
                    finish();
                })
                .setPositiveButton(R.string.battle_save_and_upload, null)
                .show();

        resultDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(
                view -> saveAndUploadBattleResult());
    }

    private void showBattleDisconnectedIfReady() {
        if (!resumed || battleDisconnectReason == null || battleSettled
                || isFinishing() || isDestroyed()) {
            return;
        }
        if (resultDialog != null && resultDialog.isShowing()) {
            return;
        }
        int myScore = resultScore != null ? resultScore : game.getCurrentScore();
        resultDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.battle_connection_lost_title)
                .setMessage(getString(R.string.battle_connection_lost_message,
                        battleDisconnectReason, myScore, opponentScore))
                .setCancelable(false)
                .setNegativeButton(R.string.return_to_menu, (dialog, which) -> finish())
                .setPositiveButton(R.string.battle_play_again, (dialog, which) -> {
                    startActivity(BattleLobbyActivity.newIntent(this, audioEnabled));
                    finish();
                })
                .show();
    }

    private String resolveBattleTitle(String result) {
        if ("WIN".equals(result)) {
            return getString(R.string.battle_result_win);
        }
        if ("LOSE".equals(result)) {
            return getString(R.string.battle_result_lose);
        }
        return getString(R.string.battle_result_draw);
    }

    private void saveAndUploadBattleResult() {
        String playerName = battleSelfName;
        GameDifficulty selected = difficulty;
        int score = resultScore != null ? resultScore : 0;
        long playedAt = resultTime > 0 ? resultTime : System.currentTimeMillis();
        String round = resultRound != null ? resultRound : UUID.randomUUID().toString();

        setDialogButtonsEnabled(resultDialog, false);
        ScoreStorage.run(this, dao -> {
            dao.add(selected, playerName, score, playedAt, round);
            return null;
        }).whenCompleteAsync((unused, failure) -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (failure != null) {
                Log.e(TAG, "Could not save battle result locally", failure);
                setDialogButtonsEnabled(resultDialog, true);
                Toast.makeText(this, R.string.ranking_save_failed, Toast.LENGTH_LONG).show();
                return;
            }
            uploadToCloudAndFinish(selected, playerName, score, playedAt, round,
                    R.string.battle_upload_done, R.string.battle_upload_local_only);
        }, getMainExecutor());
    }

    private void showPendingResult() {
        if (!resumed || resultScore == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (resultSaved) {
            startActivity(ScoreBoardActivity.newIntent(this, difficulty, openCloudAfterSave));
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
                .setNeutralButton(R.string.play_again, (dialog, which) -> {
                    resultScore = null;
                    recreate();
                })
                .setPositiveButton(R.string.save_result, null)
                .setOnCancelListener(dialog -> finish())
                .show();
        resultEntry = new ScoreEntry(resultDialog, false);
        resultEntry.name.setText(draftName);
        resultDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> saveResult());
    }

    private void saveResult() {
        String playerName = resultEntry.readName();
        if (playerName == null) {
            return;
        }
        serverConfig.saveLastPlayerName(playerName);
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
                setSavePending(false);
                resultEntry.name.setError(getString(R.string.ranking_save_failed));
                return;
            }
            uploadToCloudAndFinish(selected, playerName, score, playedAt, round,
                    R.string.ranking_upload_success, R.string.ranking_upload_offline);
        }, getMainExecutor());
    }

    /** 本地 SQLite 落库成功后异步 POST /api/ranks 同步云端；Android 17 访问局域网先检查权限，不可达或拒权时平滑降级。 */
    private void uploadToCloudAndFinish(GameDifficulty selected, String playerName, int score,
                                        long playedAt, String round,
                                        int successToastRes, int offlineToastRes) {
        String host = serverConfig.getHost();
        if (!lanPermission.hasPermissionForHost(host)) {
            lanPermission.runWithPermission(host,
                    () -> performCloudUpload(selected, playerName, score, playedAt, round,
                            successToastRes, offlineToastRes),
                    () -> {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        Toast.makeText(GameActivity.this,
                                R.string.lan_permission_denied_saved_local, Toast.LENGTH_LONG).show();
                        resultSaved = true;
                        openCloudAfterSave = false;
                        if (battleMode) {
                            showBattleSettlementIfReady();
                        } else {
                            showPendingResult();
                        }
                    });
            return;
        }
        performCloudUpload(selected, playerName, score, playedAt, round,
                successToastRes, offlineToastRes);
    }

    private void performCloudUpload(GameDifficulty selected, String playerName, int score,
                                    long playedAt, String round,
                                    int successToastRes, int offlineToastRes) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        CloudRankItem item = new CloudRankItem(playerName, score, selected, playedAt, round);
        activeUploadCall = CloudRankClient.uploadRank(
                serverConfig.getHttpBaseUrl(),
                item,
                getMainExecutor(),
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(CloudRankClient.UploadResult result) {
                        activeUploadCall = null;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        Toast.makeText(GameActivity.this, successToastRes, Toast.LENGTH_SHORT).show();
                        resultSaved = true;
                        openCloudAfterSave = true;
                        if (battleMode) {
                            showBattleSettlementIfReady();
                        } else {
                            showPendingResult();
                        }
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        activeUploadCall = null;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        Log.w(TAG, "Cloud upload failed, kept local score: " + errorMessage);
                        Toast.makeText(GameActivity.this, offlineToastRes, Toast.LENGTH_LONG).show();
                        resultSaved = true;
                        openCloudAfterSave = false;
                        if (battleMode) {
                            showBattleSettlementIfReady();
                        } else {
                            showPendingResult();
                        }
                    }
                });
    }

    private void setSavePending(boolean pending) {
        resultEntry.name.setEnabled(!pending);
        resultDialog.setCancelable(!pending);
        resultDialog.setCanceledOnTouchOutside(!pending);
        setDialogButtonsEnabled(resultDialog, !pending);
    }

    private static void setDialogButtonsEnabled(AlertDialog dialog, boolean enabled) {
        if (dialog == null) {
            return;
        }
        int[] buttons = {
                AlertDialog.BUTTON_POSITIVE,
                AlertDialog.BUTTON_NEGATIVE,
                AlertDialog.BUTTON_NEUTRAL
        };
        for (int which : buttons) {
            if (dialog.getButton(which) != null) {
                dialog.getButton(which).setEnabled(enabled);
            }
        }
    }

    private static void dismissDialogQuietly(AlertDialog dialog) {
        if (dialog != null) {
            dialog.setOnCancelListener(null);
            dialog.dismiss();
        }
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
            activity.onLocalGameOver(msg.arg1, (Long) msg.obj);
        }
    }
}
