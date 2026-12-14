package edu.hitsz.dao;

import static edu.hitsz.dao.RankDbHelper.DIFFICULTY;
import static edu.hitsz.dao.RankDbHelper.ID;
import static edu.hitsz.dao.RankDbHelper.NAME;
import static edu.hitsz.dao.RankDbHelper.ORDER_BY;
import static edu.hitsz.dao.RankDbHelper.ROUND_ID;
import static edu.hitsz.dao.RankDbHelper.SCORE;
import static edu.hitsz.dao.RankDbHelper.TABLE;
import static edu.hitsz.dao.RankDbHelper.TIME;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.network.CloudRankItem;
import edu.hitsz.score.ScoreRecord;

/** ScoreDao 的 SQLite 实现：经 RankDbHelper 管理 rank.db，由 ScoreStorage 后台线程统一调用。 */
public final class SQLiteScoreDao implements ScoreDao, AutoCloseable {
    private final RankDbHelper helper;

    public SQLiteScoreDao(Context context) {
        helper = new RankDbHelper(context);
    }

    @Override
    public void add(GameDifficulty difficulty, String playerName, int score, long playedAt,
                    String roundId) {
        ContentValues values = new ContentValues();
        values.put(DIFFICULTY, difficulty.name());
        values.put(NAME, Objects.requireNonNull(playerName));
        values.put(SCORE, score);
        values.put(TIME, playedAt);
        SQLiteDatabase db = helper.getWritableDatabase();
        // 手动添加直接插入；游戏结算带 roundId 配合 CONFLICT_IGNORE 从数据库层防重。
        if (roundId == null) {
            db.insertOrThrow(TABLE, null, values);
            return;
        }
        values.put(ROUND_ID, roundId);
        long rowId = db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
        // 插入被忽略时，确认库中已有这一局才算保存成功。
        if (rowId == -1 && DatabaseUtils.queryNumEntries(db, TABLE, ROUND_ID + " = ?",
                new String[] {roundId}) == 0) {
            throw new SQLiteException("Could not save leaderboard round");
        }
    }

    @Override
    public List<ScoreRecord> findByDifficulty(GameDifficulty difficulty) {
        List<ScoreRecord> scores = new ArrayList<>();
        // 按难度索引查榜，try-with-resources 确保 Cursor 自动关闭防泄漏。
        try (Cursor cursor = helper.getReadableDatabase().query(TABLE,
                new String[] {ID, NAME, SCORE, TIME}, DIFFICULTY + " = ?",
                new String[] {difficulty.name()}, null, null, ORDER_BY)) {
            while (cursor.moveToNext()) {
                scores.add(new ScoreRecord(cursor.getLong(0), cursor.getString(1),
                        cursor.getInt(2), cursor.getLong(3)));
            }
        }
        return scores;
    }

    @Override
    public boolean delete(GameDifficulty difficulty, long id) {
        // 同时匹配难度和记录 ID，确保只删除指定榜单中的一条成绩。
        return helper.getWritableDatabase().delete(TABLE, DIFFICULTY + " = ? AND " + ID + " = ?",
                new String[] {difficulty.name(), Long.toString(id)}) > 0;
    }

    /** 导出本地全部难度的成绩用于云端批量同步，优先保留原 round_id 实现跨端幂等去重。 */
    public List<CloudRankItem> exportAllForCloudSync(String clientId) {
        List<CloudRankItem> items = new ArrayList<>();
        try (Cursor cursor = helper.getReadableDatabase().query(TABLE,
                new String[] {ID, NAME, SCORE, DIFFICULTY, TIME, ROUND_ID},
                null, null, null, null, ORDER_BY)) {
            while (cursor.moveToNext()) {
                long rowId = cursor.getLong(0);
                String name = cursor.getString(1);
                int score = cursor.getInt(2);
                GameDifficulty diff = GameDifficulty.fromName(cursor.getString(3));
                long playedAt = cursor.getLong(4);
                String roundId = cursor.getString(5);
                if (roundId == null || roundId.isBlank()) {
                    // 手动添加的成绩没有局号，用客户端标识和数据库主键生成固定局号，避免重复上传时多次入榜。
                    roundId = "local-" + clientId + "-" + rowId;
                }
                items.add(new CloudRankItem(name, score, diff, playedAt, roundId));
            }
        }
        return items;
    }

    @Override
    public void close() {
        helper.close();
    }
}
