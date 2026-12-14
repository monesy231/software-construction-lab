package edu.hitsz.server.http;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于 SQLite JDBC 的服务端排行榜 DAO（对应实验五讲义推荐的 SQLite 持久化与 ORDER BY score DESC 查询）。
 */
public final class SqliteServerRankDao implements ServerRankDao {
    private static final String TABLE = "cloud_rank";
    private static final String ORDER_BY = "score DESC, played_at DESC, id DESC";

    private final Connection connection;

    public SqliteServerRankDao(Path dbFile) {
        try {
            Class.forName("org.sqlite.JDBC");
            Path parent = dbFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
            initSchema();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize SQLite server database: " + dbFile, e);
        }
    }

    /** 按难度和排名顺序建立联合索引，便于直接查询某一难度的前几名。 */
    private void initSchema() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "name TEXT NOT NULL, "
                    + "score INTEGER NOT NULL, "
                    + "difficulty TEXT NOT NULL, "
                    + "played_at INTEGER NOT NULL, "
                    + "round_id TEXT UNIQUE)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_cloud_rank_diff_score ON " + TABLE
                    + " (difficulty, " + ORDER_BY + ")");
        }
    }

    /** 有局号时先查重，数据库的 UNIQUE 约束也会拦截重复写入。 */
    @Override
    public synchronized InsertResult insert(CloudRankRecord raw) {
        CloudRankRecord record = raw.validatedCopy();
        try {
            if (record.getRoundId() != null) {
                CloudRankRecord existing = findByRoundId(record.getRoundId());
                if (existing != null) {
                    return new InsertResult(false, existing);
                }
            }
            String sql = "INSERT OR IGNORE INTO " + TABLE
                    + " (name, score, difficulty, played_at, round_id) VALUES (?, ?, ?, ?, ?)";
            try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, record.getName());
                ps.setInt(2, record.getScore());
                ps.setString(3, record.getDifficulty());
                ps.setLong(4, record.getPlayedAt());
                if (record.getRoundId() == null) {
                    ps.setNull(5, Types.VARCHAR);
                } else {
                    ps.setString(5, record.getRoundId());
                }
                int affected = ps.executeUpdate();
                if (affected == 0 && record.getRoundId() != null) {
                    CloudRankRecord existing = findByRoundId(record.getRoundId());
                    return new InsertResult(false, existing != null ? existing : record);
                }
                long generatedId = 0;
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        generatedId = keys.getLong(1);
                    }
                }
                record.setId(generatedId);
                return new InsertResult(true, record);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to insert cloud rank record", e);
        }
    }

    private CloudRankRecord findByRoundId(String roundId) throws SQLException {
        String sql = "SELECT id, name, score, difficulty, played_at, round_id FROM " + TABLE
                + " WHERE round_id = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, roundId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return readRow(rs);
                }
                return null;
            }
        }
    }

    /** 高分优先，同分时较新的成绩在前。时间也相同时按主键降序排列。 */
    @Override
    public synchronized List<CloudRankRecord> queryByDifficultyOrderByScoreDesc(
            String difficulty, int limit) {
        String normDiff = CloudRankRecord.normalizeDifficulty(difficulty);
        int safeLimit = clampLimit(limit);
        String sql = "SELECT id, name, score, difficulty, played_at, round_id FROM " + TABLE
                + " WHERE difficulty = ? ORDER BY " + ORDER_BY + " LIMIT ?";
        List<CloudRankRecord> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, normDiff);
            ps.setInt(2, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(readRow(rs));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query cloud ranks by difficulty", e);
        }
    }

    @Override
    public synchronized List<CloudRankRecord> queryAllOrderByScoreDesc(int limit) {
        int safeLimit = clampLimit(limit);
        String sql = "SELECT id, name, score, difficulty, played_at, round_id FROM " + TABLE
                + " ORDER BY " + ORDER_BY + " LIMIT ?";
        List<CloudRankRecord> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(readRow(rs));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query all cloud ranks", e);
        }
    }

    private CloudRankRecord readRow(ResultSet rs) throws SQLException {
        return new CloudRankRecord(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getInt("score"),
                rs.getString("difficulty"),
                rs.getLong("played_at"),
                rs.getString("round_id")
        );
    }

    private static int clampLimit(int limit) {
        if (limit <= 0) {
            return 50;
        }
        return Math.min(limit, 200);
    }

    @Override
    public synchronized void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 关闭阶段忽略次要错误。
        }
    }
}
