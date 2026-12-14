package edu.hitsz.server.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 零原生依赖的 JSON 原子写服务端排行榜 DAO，作为 SQLite 驱动不可用时的回退实现。
 */
public final class JsonFileServerRankDao implements ServerRankDao {
    /** 与 SQLite 一致，依次按分数、时间和编号降序排列。 */
    private static final Comparator<CloudRankRecord> RANK_ORDER = Comparator
            .comparingInt(CloudRankRecord::getScore)
            .thenComparingLong(CloudRankRecord::getPlayedAt)
            .thenComparingLong(CloudRankRecord::getId)
            .reversed();

    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Store store;

    public JsonFileServerRankDao(Path file) {
        this.file = file.toAbsolutePath();
        this.store = load();
    }

    @Override
    public synchronized InsertResult insert(CloudRankRecord raw) {
        CloudRankRecord record = raw.validatedCopy();
        if (record.getRoundId() != null) {
            for (CloudRankRecord existing : store.records) {
                if (record.getRoundId().equals(existing.getRoundId())) {
                    return new InsertResult(false, existing);
                }
            }
        }
        long id = store.nextId++;
        record.setId(id);
        store.records.add(record);
        save();
        return new InsertResult(true, record);
    }

    @Override
    public synchronized List<CloudRankRecord> queryByDifficultyOrderByScoreDesc(
            String difficulty, int limit) {
        String normDiff = CloudRankRecord.normalizeDifficulty(difficulty);
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        List<CloudRankRecord> filtered = new ArrayList<>();
        for (CloudRankRecord record : store.records) {
            if (normDiff.equals(record.getDifficulty())) {
                filtered.add(record);
            }
        }
        filtered.sort(RANK_ORDER);
        return filtered.size() > safeLimit ? new ArrayList<>(filtered.subList(0, safeLimit)) : filtered;
    }

    @Override
    public synchronized List<CloudRankRecord> queryAllOrderByScoreDesc(int limit) {
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        List<CloudRankRecord> all = new ArrayList<>(store.records);
        all.sort(RANK_ORDER);
        return all.size() > safeLimit ? new ArrayList<>(all.subList(0, safeLimit)) : all;
    }

    private Store load() {
        if (!Files.exists(file)) {
            return new Store();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Store loaded = gson.fromJson(json, Store.class);
            if (loaded == null) {
                return new Store();
            }
            if (loaded.records == null) {
                loaded.records = new ArrayList<>();
            }
            if (loaded.nextId <= 0) {
                loaded.nextId = 1;
            }
            return loaded;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load JSON rank store: " + file, e);
        }
    }

    /** 先写临时文件，再尝试原子替换。若替换失败且临时文件仍存在，则尝试普通移动。 */
    private void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(store), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // 文件系统可能不支持原子移动。
            try {
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                if (Files.exists(tmp)) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException fallback) {
                throw new IllegalStateException("Failed to persist JSON rank store: " + file, fallback);
            }
        }
    }

    private static final class Store {
        long nextId = 1L;
        List<CloudRankRecord> records = new ArrayList<>();
    }
}
