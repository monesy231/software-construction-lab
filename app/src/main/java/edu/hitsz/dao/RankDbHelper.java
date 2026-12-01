package edu.hitsz.dao;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

/** 管理排行榜数据库的建表和版本。 */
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
    // 同分时新成绩靠前，连时间都相同则用记录 ID 决定先后。
    static final String ORDER_BY = SCORE + " DESC, " + TIME + " DESC, " + ID + " DESC";

    RankDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        // 局号唯一，防止同一局重复入榜。手动添加的成绩允许局号为空。
        db.execSQL("CREATE TABLE " + TABLE + " ("
                + ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + NAME + " TEXT NOT NULL, "
                + SCORE + " INTEGER NOT NULL, "
                + TIME + " INTEGER NOT NULL, "
                + DIFFICULTY + " TEXT NOT NULL, "
                + ROUND_ID + " TEXT UNIQUE)");
        // 先按难度筛选，再按榜单顺序读取，索引采用相同的列顺序。
        db.execSQL("CREATE INDEX rank_by_difficulty ON " + TABLE
                + " (" + DIFFICULTY + ", " + ORDER_BY + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 目前只有初始版本。新增版本时需要提供保留成绩的迁移逻辑。
        throw new SQLiteException("No leaderboard migration from " + oldVersion + " to " + newVersion);
    }
}
