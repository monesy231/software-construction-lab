package edu.hitsz;

import android.content.Context;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import edu.hitsz.dao.SQLiteScoreDao;
import edu.hitsz.dao.ScoreDao;
import edu.hitsz.network.CloudRankItem;

/** 游戏结算与排行榜共用后台存储入口，普通读写通过 ScoreDao 接口完成。 */
final class ScoreStorage {
    // 用单个工作线程依次执行 SQLite 读写，避免磁盘操作阻塞主线程。
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "ScoreStorage"));
    // 两个页面共用一个 DAO，只在存储线程中创建和访问。
    private static SQLiteScoreDao dao;

    private ScoreStorage() {
    }

    /** 页面通过返回的 CompletableFuture 接收结果，更新界面时指定主线程执行器。 */
    static <T> CompletableFuture<T> run(Context context, Function<ScoreDao, T> action) {
        // 使用应用上下文，让共享存储不持有任何页面。
        Context appContext = context.getApplicationContext();
        return CompletableFuture.supplyAsync(() -> {
            if (dao == null) {
                dao = new SQLiteScoreDao(appContext);
            }
            return action.apply(dao);
        }, WORKER);
    }

    /** 在后台线程导出全部本地成绩供云端排行榜批量同步使用。 */
    static CompletableFuture<List<CloudRankItem>> exportForCloudSync(Context context, String clientId) {
        Context appContext = context.getApplicationContext();
        return CompletableFuture.supplyAsync(() -> {
            if (dao == null) {
                dao = new SQLiteScoreDao(appContext);
            }
            return dao.exportAllForCloudSync(clientId);
        }, WORKER);
    }
}
