package edu.hitsz.network;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.score.ScoreRecord;

/**
 * 云端排行榜 HTTP JSON 数据模型，与服务端 CloudRankRecord 字段严格一致。
 */
public final class CloudRankItem {
    public long id;
    public String name;
    public int score;
    public String difficulty;
    public long playedAt;
    // 单局上传和批量补传共用同一局号，服务端据此去重。
    public String roundId;

    public CloudRankItem() {
    }

    public CloudRankItem(String name, int score, GameDifficulty difficulty,
                         long playedAt, String roundId) {
        this.name = name;
        this.score = score;
        this.difficulty = difficulty.name();
        this.playedAt = playedAt;
        this.roundId = roundId;
    }

    /** 转换为界面通用的 ScoreRecord，便于直接复用 RankAdapter 展示。 */
    public ScoreRecord toScoreRecord() {
        String safeName = (name == null || name.isBlank()) ? "匿名玩家" : name;
        long safeTime = playedAt > 0 ? playedAt : System.currentTimeMillis();
        return new ScoreRecord(id, safeName, Math.max(0, score), safeTime);
    }
}
