package edu.hitsz.score;

/** 一条排行榜成绩。ID 用于定位记录，playedAt 保存毫秒时间戳。 */
public record ScoreRecord(long id, String playerName, int score, long playedAt) {
}
