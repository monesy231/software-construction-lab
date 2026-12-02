package edu.hitsz.server.http;

import java.util.List;

/**
 * 服务端排行榜 DAO 接口：封装入库、去重与按分降序查询，解耦 HTTP 接口与底层存储。
 */
public interface ServerRankDao extends AutoCloseable {

    /**
     * 插入一条云端成绩；当 roundId 非空且已存在时保持幂等不重复插入。
     * 返回包含落库结果与记录 ID 的插入结果。
     */
    InsertResult insert(CloudRankRecord record);

    /** 查询指定难度的全服榜单（按 score DESC, played_at DESC, id DESC 排序）。 */
    List<CloudRankRecord> queryByDifficultyOrderByScoreDesc(String difficulty, int limit);

    /** 查询全难度全服榜单（按 score DESC, played_at DESC, id DESC 排序）。 */
    List<CloudRankRecord> queryAllOrderByScoreDesc(int limit);

    @Override
    default void close() {
    }

    /** 记录入库结果，区分新插入与按 roundId 幂等跳过。 */
    final class InsertResult {
        private final boolean inserted;
        private final CloudRankRecord record;

        public InsertResult(boolean inserted, CloudRankRecord record) {
            this.inserted = inserted;
            this.record = record;
        }

        public boolean isInserted() {
            return inserted;
        }

        public CloudRankRecord getRecord() {
            return record;
        }
    }
}
