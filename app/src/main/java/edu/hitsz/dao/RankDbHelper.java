package edu.hitsz.dao;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

/** 供 SQLiteScoreDao 使用的 SQLiteOpenHelper，管理 rank.db 建表、联合索引及版本。 */
final class RankDbHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "rank.db";
    private static final int DB_VERSION = 1;

    static final String TABLE = "rank";
    static final String ID = "_id";
    static final String NAME = "name";
    static final String SCORE = "score";
    static final String TIME = "time";
    static final String DIFFICULTY = "difficulty";
    static final String ROUND_ID = "round_id";
    // 排序规则：分数降序、同分新成绩优先、时间相同按 _id 降序。
    static final String ORDER_BY = SCORE + " DESC, " + TIME + " DESC, " + ID + " DESC";

    RankDbHelper(Context context) {
        // 用应用上下文管理私有数据库 rank.db，避免长期持有 Activity。
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        // 6 列建表：round_id 唯一约束防同局重复入榜，手动添加允许 NULL。
        db.execSQL("CREATE TABLE " + TABLE + " ("
                + ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + NAME + " TEXT NOT NULL, "
                + SCORE + " INTEGER NOT NULL, "
                + TIME + " INTEGER NOT NULL, "
                + DIFFICULTY + " TEXT NOT NULL, "
                + ROUND_ID + " TEXT UNIQUE)");
        // 联合索引按“难度筛选 + 排序列”顺序建立，加速分难度查榜。
        db.execSQL("CREATE INDEX rank_by_difficulty ON " + TABLE
                + " (" + DIFFICULTY + ", " + ORDER_BY + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 目前只有初始版本。新增版本时需要提供保留成绩的迁移逻辑。
        throw new SQLiteException("No leaderboard migration from " + oldVersion + " to " + newVersion);
    }
}
