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

/** 供 GameActivity 结算保存与 ScoreBoardActivity 查/增/删/云端同步共用的后台存储入口，底层经 ScoreDao 委托给 SQLiteScoreDao。 */
final class ScoreStorage {
    // 单线程线程池串行执行 SQLite 读写，避免磁盘 I/O 阻塞主线程及并发写锁冲突。
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "ScoreStorage"));
    // 两个页面共用一个 DAO，只在存储线程中创建和访问。
    private static SQLiteScoreDao dao;

    private ScoreStorage() {
    }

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
