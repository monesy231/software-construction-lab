package edu.hitsz.server.http;

import java.util.Locale;

/**
 * 云端排行榜记录 DTO，兼容实验五最小字段（name、score）及多难度同步字段（difficulty、playedAt、roundId）。
 */
public final class CloudRankRecord {
    public static final String DIFFICULTY_EASY = "EASY";
    public static final String DIFFICULTY_NORMAL = "NORMAL";
    public static final String DIFFICULTY_HARD = "HARD";
    public static final int MAX_NAME_LENGTH = 24;

    private long id;
    private String name;
    private int score;
    private String difficulty;
    private long playedAt;
    // 允许只传昵称和分数。未提供局号时，每次上传都是新记录。
    private String roundId;

    public CloudRankRecord() {
    }

    public CloudRankRecord(long id, String name, int score, String difficulty,
                           long playedAt, String roundId) {
        this.id = id;
        this.name = name;
        this.score = score;
        this.difficulty = difficulty;
        this.playedAt = playedAt;
        this.roundId = roundId;
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getScore() {
        return score;
    }

    public void setScore(int score) {
        this.score = score;
    }

    public String getDifficulty() {
        return difficulty;
    }

    public void setDifficulty(String difficulty) {
        this.difficulty = difficulty;
    }

    public long getPlayedAt() {
        return playedAt;
    }

    public void setPlayedAt(long playedAt) {
        this.playedAt = playedAt;
    }

    public String getRoundId() {
        return roundId;
    }

    public void setRoundId(String roundId) {
        this.roundId = roundId;
    }

    /** 规范化难度字符串；未传或非法值回退为 EASY，兼容讲义最小 JSON 报文。 */
    public static String normalizeDifficulty(String raw) {
        if (raw == null || raw.isBlank()) {
            return DIFFICULTY_EASY;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (DIFFICULTY_NORMAL.equals(upper) || DIFFICULTY_HARD.equals(upper)
                || DIFFICULTY_EASY.equals(upper)) {
            return upper;
        }
        return DIFFICULTY_EASY;
    }

    /** 判断查询参数是否为合法单一难度。 */
    public static boolean isSpecificDifficulty(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return DIFFICULTY_EASY.equals(upper)
                || DIFFICULTY_NORMAL.equals(upper)
                || DIFFICULTY_HARD.equals(upper);
    }

    /** 校验并清理客户端提交的记录，非法时抛出 IllegalArgumentException。 */
    public CloudRankRecord validatedCopy() {
        String trimmedName = name == null ? "" : name.trim();
        if (trimmedName.isEmpty() || trimmedName.codePoints().allMatch(
                ch -> Character.isWhitespace(ch) || Character.isSpaceChar(ch))) {
            throw new IllegalArgumentException("name is required");
        }
        if (trimmedName.length() > MAX_NAME_LENGTH) {
            trimmedName = trimmedName.substring(0, MAX_NAME_LENGTH);
        }
        if (score < 0) {
            throw new IllegalArgumentException("score must be >= 0");
        }
        String normDiff = normalizeDifficulty(difficulty);
        long timestamp = playedAt > 0 ? playedAt : System.currentTimeMillis();
        String normRoundId = (roundId == null || roundId.isBlank()) ? null : roundId.trim();
        if (normRoundId != null && normRoundId.length() > 96) {
            normRoundId = normRoundId.substring(0, 96);
        }
        return new CloudRankRecord(id, trimmedName, score, normDiff, timestamp, normRoundId);
    }
}
