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
 * 游戏页面负责按难度创建 Game，并在主线程处理结算。
 * 单机结束后可填写昵称，对战模式沿用大厅昵称并等待服务端判定胜负。
 * 两种模式都先保存到本地 SQLite，再尝试上传到云端。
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
            // 大厅已建立连接。以服务端分配的房间和难度开局，沿用同一条 Socket 连接。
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
            // 单机页面重建时，恢复上次结算的分数、昵称草稿和保存进度。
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

        // 三种难度共用 Game 的游戏循环，各子类实现自己的难度规则。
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

    /** 将本方分数和生命值发给服务端，在主线程把对手状态更新到画布和等待弹窗。 */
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

            // 以服务端的 GAME_OVER 为准。忽略重复通知，首次结算时关闭等待和退出确认弹窗。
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

            // 连接中断后暂停本局，玩家可返回菜单或进入大厅重新匹配。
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

    /** Android 13 起通过系统返回回调处理退房，旧版本在 onKeyDown 中处理。 */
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

    /** 中途退出需确认。服务端保留已收到的分数，双方结束后按分数判定胜负。 */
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

    /** 回到前台时按当前状态继续游戏，或显示等待、结算、断线提示。 */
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

    /** 页面暂停时停止游戏循环，若本局尚未结束则请求暂停音频。 */
    @Override
    protected void onPause() {
        resumed = false;
        game.pauseGame();
        super.onPause();
    }

    /** 保存单机结算进度。重建后继续使用同一局号，避免再次保存时重复入榜。 */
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

    /** 页面销毁时移除未处理的消息和网络回调，关闭弹窗并释放音频资源。 */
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

    /** GameHandler 在主线程分发结算消息，单机可直接保存，对战须等待服务端结果。 */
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

    /** 本方先阵亡时保留连接，在同一个弹窗里更新对手得分和剩余生命值。 */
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

    /** 使用匹配时的昵称保存本方成绩，本地写入成功后再上传。 */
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
        // 在 show() 后替换默认按钮监听，校验失败时弹窗会保留已输入的昵称。
        resultDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> saveResult());
    }

    /** 校验昵称后在后台保存成绩，再回到主线程处理结果。 */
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

    /** 申请局域网权限时成绩已写入本地，拒绝授权也能查看本地榜。 */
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

    /** OkHttp 异步上传成功后打开云端榜，失败则显示已保存的本地成绩。 */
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

    /** 保存期间禁用输入框和按钮，防止重复提交。 */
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
