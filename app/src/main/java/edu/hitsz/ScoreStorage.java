package edu.hitsz;

import android.content.Context;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import edu.hitsz.dao.SQLiteScoreDao;
import edu.hitsz.dao.ScoreDao;

/** 为结算页和排行榜页提供同一个后台存储入口。 */
final class ScoreStorage {
    // 单线程按提交顺序执行读写，避免磁盘操作阻塞界面。
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "ScoreStorage"));
    // 两个页面共用一个 DAO，只在存储线程中创建和访问。
    private static ScoreDao dao;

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
}
