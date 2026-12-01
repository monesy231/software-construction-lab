package edu.hitsz.dao;

import java.util.List;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.score.ScoreRecord;

/** DAO 模式数据访问接口：解耦上层界面与底层存储实现（JSON 文件或 SQLite）。 */
public interface ScoreDao {
    /** 手动添加成绩，时间使用毫秒时间戳。 */
    default void add(GameDifficulty difficulty, String playerName, int score, long playedAt) {
        add(difficulty, playerName, score, playedAt, null);
    }

    /** 同一局游戏只保存一次。局号为空时，每次都新增一条记录。 */
    void add(GameDifficulty difficulty, String playerName, int score, long playedAt, String roundId);

    /** 查询指定难度，依次按分数、时间和记录 ID 降序排列。 */
    List<ScoreRecord> findByDifficulty(GameDifficulty difficulty);

    /** 按难度和记录 ID 删除成绩，返回是否删到了记录。 */
    boolean delete(GameDifficulty difficulty, long id);
}
