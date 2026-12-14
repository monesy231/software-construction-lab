package edu.hitsz;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.network.CloudRankClient;
import edu.hitsz.network.CloudRankItem;
import edu.hitsz.network.ServerConfig;
import edu.hitsz.score.ScoreRecord;
import okhttp3.Call;

/**
 * 排行榜页面：支持「本地排行榜（SQLite）」与「云端全服榜（OkHttp + Gson）」切换，
 * 支持三档难度筛选、本地增删、Android 17 局域网权限申请以及分片幂等同步全部本地成绩至云端服务器。
 */
public class ScoreBoardActivity extends Activity {
    static final String EXTRA_SHOW_CLOUD = "edu.hitsz.extra.SHOW_CLOUD";
    private static final String TAG = "ScoreBoardActivity";
    private static final String STATE_ADD_DIALOG = "add_dialog";

    private final LanPermissionHelper lanPermission = new LanPermissionHelper(this);
    private GameDifficulty difficulty;
    private boolean showCloud;
    private boolean cloudPermissionAutoPrompted;
    private boolean skipNextResumeReload;
    private ServerConfig serverConfig;
    private RankAdapter adapter;
    private TextView emptyState;
    private TextView serverEndpointLabel;
    private View deleteSpacer;
    private Button primaryActionButton;
    private Button syncCloudButton;
    private AlertDialog activeDialog;
    private Call activeCloudCall;
    private CloudRankClient.SyncTask activeSyncTask;
    private int loadRequest;

    static Intent newIntent(Context context, GameDifficulty difficulty) {
        return newIntent(context, difficulty, false);
    }

    static Intent newIntent(Context context, GameDifficulty difficulty, boolean showCloud) {
        return new Intent(context, ScoreBoardActivity.class)
                .putExtra(GameActivity.EXTRA_DIFFICULTY, difficulty.name())
                .putExtra(EXTRA_SHOW_CLOUD, showCloud);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_score_board);

        // 在布局原有留白上加系统栏和刘海的安全距离。
        View page = findViewById(R.id.ranking_page);
        Insets contentPadding = Insets.of(page.getPaddingLeft(), page.getPaddingTop(),
                page.getPaddingRight(), page.getPaddingBottom());
        page.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(contentPadding.left + insets.left, contentPadding.top + insets.top,
                    contentPadding.right + insets.right, contentPadding.bottom + insets.bottom);
            return windowInsets;
        });

        // 首次打开读取 Intent，页面重建后优先恢复用户最近选择的难度和榜单。
        serverConfig = new ServerConfig(this);
        String selected = savedInstanceState == null
                ? getIntent().getStringExtra(GameActivity.EXTRA_DIFFICULTY)
                : savedInstanceState.getString(GameActivity.EXTRA_DIFFICULTY);
        showCloud = savedInstanceState == null
                ? getIntent().getBooleanExtra(EXTRA_SHOW_CLOUD, false)
                : savedInstanceState.getBoolean(EXTRA_SHOW_CLOUD, false);
        difficulty = GameDifficulty.fromName(selected);

        adapter = new RankAdapter(this, this::confirmDelete);
        emptyState = findViewById(R.id.ranking_empty_state);
        serverEndpointLabel = findViewById(R.id.ranking_server_endpoint);
        deleteSpacer = findViewById(R.id.ranking_delete_spacer);
        primaryActionButton = findViewById(R.id.ranking_primary_action);
        syncCloudButton = findViewById(R.id.ranking_sync_cloud);

        // ListView 没有数据时自动显示提示区，分别说明加载中、查询失败或暂无成绩。
        ListView list = findViewById(R.id.lv_rank);
        list.setEmptyView(emptyState);
        list.setAdapter(adapter);

        serverEndpointLabel.setOnClickListener(view -> openServerSettings());
        refreshServerLabel();

        RadioGroup sourcePicker = findViewById(R.id.ranking_source);
        sourcePicker.check(showCloud ? R.id.ranking_source_cloud : R.id.ranking_source_local);
        sourcePicker.setOnCheckedChangeListener((group, checkedId) -> {
            boolean nextCloud = checkedId == R.id.ranking_source_cloud;
            if (nextCloud != showCloud) {
                showCloud = nextCloud;
                list.setSelection(0);
                updateModeUi();
                reload(true, true);
            }
        });

        RadioGroup difficultyPicker = findViewById(R.id.ranking_difficulty);
        difficultyPicker.check(switch (difficulty) {
            case EASY -> R.id.ranking_easy;
            case NORMAL -> R.id.ranking_normal;
            case HARD -> R.id.ranking_hard;
        });
        difficultyPicker.setOnCheckedChangeListener((group, checkedId) -> {
            GameDifficulty next = GameDifficulty.EASY;
            if (checkedId == R.id.ranking_normal) {
                next = GameDifficulty.NORMAL;
            } else if (checkedId == R.id.ranking_hard) {
                next = GameDifficulty.HARD;
            }
            if (next != difficulty) {
                difficulty = next;
                list.setSelection(0);
                reload(true, false);
            }
        });

        primaryActionButton.setOnClickListener(view -> {
            if (showCloud) {
                reload(false, true);
            } else {
                showAddDialog();
            }
        });
        syncCloudButton.setOnClickListener(view -> syncLocalScoresToCloud());

        updateModeUi();
        if (!showCloud && savedInstanceState != null) {
            Bundle draft = savedInstanceState.getBundle(STATE_ADD_DIALOG);
            if (draft != null) {
                // 先按原难度创建弹窗，再由 Android 恢复昵称、分数和输入焦点。
                showAddDialog();
                activeDialog.onRestoreInstanceState(draft);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshServerLabel();
        if (skipNextResumeReload) {
            skipNextResumeReload = false;
            return;
        }
        boolean shouldPrompt = showCloud && !cloudPermissionAutoPrompted;
        if (shouldPrompt) {
            cloudPermissionAutoPrompted = true;
        }
        reload(false, shouldPrompt);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (lanPermission.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            // 权限回调结束后系统会立即调用 onResume，跳过该次重复 reload 以免二次弹窗或取消刚发起的请求。
            skipNextResumeReload = true;
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putString(GameActivity.EXTRA_DIFFICULTY, difficulty.name());
        outState.putBoolean(EXTRA_SHOW_CLOUD, showCloud);
        // 只保存仍在编辑的手动录入框。提交后按钮已禁用，旋转时不再恢复，以免重复入榜。
        if (activeDialog != null && activeDialog.isShowing()
                && activeDialog.findViewById(R.id.score_entry_score) != null
                && activeDialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()) {
            outState.putBundle(STATE_ADD_DIALOG, activeDialog.onSaveInstanceState());
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        lanPermission.clear();
        cancelCloudCalls();
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        super.onDestroy();
    }

    /** 云端榜不提供删除操作。隐藏行内按钮时也收起表头占位，保持各列对齐。 */
    private void updateModeUi() {
        adapter.setDeleteVisible(!showCloud);
        deleteSpacer.setVisibility(showCloud ? View.GONE : View.VISIBLE);
        primaryActionButton.setText(showCloud ? R.string.ranking_cloud_refresh : R.string.ranking_add);
    }

    private void refreshServerLabel() {
        serverEndpointLabel.setText(getString(R.string.server_http_summary,
                serverConfig.getHost(), serverConfig.getHttpPort()));
    }

    /** 改用新服务器后立即更新地址，正在查看云端榜时重新查询。 */
    private void openServerSettings() {
        activeDialog = ServerSettingsDialog.show(this, lanPermission, () -> {
            refreshServerLabel();
            if (showCloud) {
                reload(true, true);
            }
        });
    }

    private void cancelCloudCalls() {
        if (activeCloudCall != null) {
            activeCloudCall.cancel();
            activeCloudCall = null;
        }
        if (activeSyncTask != null) {
            activeSyncTask.cancel();
            activeSyncTask = null;
        }
    }

    private void reload(boolean clearRows, boolean allowPermissionPrompt) {
        // 递增 loadRequest 丢弃过期异步结果，避免快速切换来源或难度时旧请求覆盖新榜。
        int request = ++loadRequest;
        if (activeCloudCall != null) {
            activeCloudCall.cancel();
            activeCloudCall = null;
        }
        GameDifficulty selected = difficulty;
        if (clearRows) {
            adapter.replace(List.of());
        }
        if (showCloud) {
            loadCloudRanks(request, selected, allowPermissionPrompt);
        } else {
            loadLocalRanks(request, selected);
        }
    }

    /** 在后台按难度查询 SQLite，再通过主线程更新 ListView。 */
    private void loadLocalRanks(int request, GameDifficulty selected) {
        emptyState.setText(R.string.ranking_loading);
        ScoreStorage.run(this, dao -> dao.findByDifficulty(selected))
                .whenCompleteAsync((records, failure) -> {
                    if (isFinishing() || isDestroyed() || request != loadRequest || showCloud) {
                        return;
                    }
                    if (failure != null) {
                        Log.e(TAG, "Could not load local ranking", failure);
                        emptyState.setText(R.string.ranking_load_failed);
                        adapter.replace(List.of());
                        return;
                    }
                    emptyState.setText(R.string.ranking_empty);
                    adapter.replace(records);
                }, getMainExecutor());
    }

    /** 切换难度时若仍缺权限，只显示提示，避免每次筛选都弹出授权框。 */
    private void loadCloudRanks(int request, GameDifficulty selected, boolean allowPermissionPrompt) {
        String host = serverConfig.getHost();
        if (!lanPermission.hasPermissionForHost(host)) {
            if (!allowPermissionPrompt) {
                emptyState.setText(R.string.lan_permission_denied);
                adapter.replace(List.of());
                return;
            }
            cloudPermissionAutoPrompted = true;
            emptyState.setText(R.string.lan_permission_requesting);
            lanPermission.runWithPermission(host,
                    () -> executeCloudRankFetch(request, selected),
                    () -> {
                        if (isFinishing() || isDestroyed() || request != loadRequest || !showCloud) {
                            return;
                        }
                        emptyState.setText(R.string.lan_permission_denied);
                        adapter.replace(List.of());
                    });
            return;
        }
        executeCloudRankFetch(request, selected);
    }

    private void executeCloudRankFetch(int request, GameDifficulty selected) {
        if (isFinishing() || isDestroyed() || request != loadRequest || !showCloud) {
            return;
        }
        emptyState.setText(R.string.ranking_cloud_loading);
        activeCloudCall = CloudRankClient.fetchRanks(
                serverConfig.getHttpBaseUrl(),
                selected,
                getMainExecutor(),
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(List<ScoreRecord> records) {
                        if (isFinishing() || isDestroyed() || request != loadRequest || !showCloud) {
                            return;
                        }
                        emptyState.setText(R.string.ranking_cloud_empty);
                        adapter.replace(records);
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        if (isFinishing() || isDestroyed() || request != loadRequest || !showCloud) {
                            return;
                        }
                        Log.w(TAG, "Could not load cloud ranking: " + errorMessage);
                        emptyState.setText(getString(R.string.ranking_cloud_load_failed, errorMessage));
                        adapter.replace(List.of());
                    }
                });
    }

    /** 读取本地 SQLite 全部成绩，按每批 100 条自动分片幂等同步至云端服务器。 */
    private void syncLocalScoresToCloud() {
        if (activeSyncTask != null) {
            return;
        }
        String host = serverConfig.getHost();
        if (!lanPermission.hasPermissionForHost(host)) {
            Toast.makeText(this, R.string.lan_permission_requesting, Toast.LENGTH_SHORT).show();
            lanPermission.runWithPermission(host,
                    this::startLocalExportAndSync,
                    () -> {
                        if (!isFinishing() && !isDestroyed()) {
                            Toast.makeText(this, R.string.lan_permission_denied, Toast.LENGTH_LONG).show();
                        }
                    });
            return;
        }
        startLocalExportAndSync();
    }

    private void startLocalExportAndSync() {
        if (isFinishing() || isDestroyed() || activeSyncTask != null) {
            return;
        }
        syncCloudButton.setEnabled(false);
        Toast.makeText(this, R.string.ranking_syncing, Toast.LENGTH_SHORT).show();
        String clientId = serverConfig.getOrCreateClientId();
        ScoreStorage.exportForCloudSync(this, clientId).whenCompleteAsync((items, failure) -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (failure != null) {
                syncCloudButton.setEnabled(true);
                Toast.makeText(this, R.string.ranking_load_failed, Toast.LENGTH_LONG).show();
                return;
            }
            if (items == null || items.isEmpty()) {
                syncCloudButton.setEnabled(true);
                Toast.makeText(this, R.string.ranking_sync_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            uploadSyncBatch(items);
        }, getMainExecutor());
    }

    private void uploadSyncBatch(List<CloudRankItem> items) {
        activeSyncTask = CloudRankClient.syncBatch(
                serverConfig.getHttpBaseUrl(),
                items,
                getMainExecutor(),
                new CloudRankClient.ResultCallback<>() {
                    @Override
                    public void onSuccess(CloudRankClient.SyncResult result) {
                        activeSyncTask = null;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        syncCloudButton.setEnabled(true);
                        Toast.makeText(ScoreBoardActivity.this,
                                getString(R.string.ranking_sync_success, result.synced(), result.skipped()),
                                Toast.LENGTH_LONG).show();
                        if (showCloud) {
                            reload(false, false);
                        }
                    }

                    @Override
                    public void onFailure(String errorMessage) {
                        activeSyncTask = null;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        syncCloudButton.setEnabled(true);
                        Toast.makeText(ScoreBoardActivity.this,
                                getString(R.string.ranking_sync_failed, errorMessage),
                                Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void showAddDialog() {
        GameDifficulty selected = difficulty;
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.ranking_add_title, selected.getDisplayName()))
                .setView(R.layout.dialog_score_entry)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ranking_add_save, null)
                .show();
        AlertDialog dialog = activeDialog;
        ScoreEntry entry = new ScoreEntry(dialog, true);
        String lastName = serverConfig.getLastPlayerName();
        if (!lastName.isEmpty()) {
            entry.name.setText(lastName);
        }
        // 弹窗显示后再绑定保存按钮，校验失败时保留输入，写入成功后才关闭。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = entry.readName();
            if (name == null) {
                return;
            }
            Integer score = entry.readScore();
            if (score == null) {
                return;
            }
            serverConfig.saveLastPlayerName(name);
            long addedAt = System.currentTimeMillis();
            completeMutation(dialog, ScoreStorage.run(this, dao -> {
                dao.add(selected, name, score, addedAt);
                return null;
            }), R.string.ranking_save_failed);
        });
    }

    /** 删除前确认昵称和分数，按难度与记录 ID 删除，避免误删同名成绩。 */
    private void confirmDelete(ScoreRecord record) {
        GameDifficulty selected = difficulty;
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.ranking_delete_title)
                .setMessage(getString(R.string.ranking_delete_message,
                        record.playerName(), record.score()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ranking_delete_title, null)
                .show();
        AlertDialog dialog = activeDialog;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view ->
                completeMutation(dialog, ScoreStorage.run(this,
                        dao -> dao.delete(selected, record.id())), R.string.ranking_delete_failed));
    }

    /** 新增和删除共用完成回调。成功后重新查榜，失败时保留弹窗供重试。 */
    private void completeMutation(AlertDialog dialog, CompletableFuture<?> operation,
                                  int failureMessage) {
        setMutationPending(dialog, true);
        operation.whenCompleteAsync((result, failure) -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (failure != null) {
                Log.e(TAG, "Could not update ranking", failure);
                setMutationPending(dialog, false);
                Toast.makeText(this, failureMessage, Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            reload(false, false);
        }, getMainExecutor());
    }

    private void setMutationPending(AlertDialog dialog, boolean pending) {
        dialog.setCancelable(!pending);
        dialog.setCanceledOnTouchOutside(!pending);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!pending);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!pending);
    }
}
