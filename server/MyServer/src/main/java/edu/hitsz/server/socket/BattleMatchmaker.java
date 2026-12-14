package edu.hitsz.server.socket;

import edu.hitsz.server.http.CloudRankRecord;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 线程安全的双人匹配与对战协调器：
 * 1. 配对开局（同难度快速匹配队列 + 指定房间号配对），凑齐 2 人同步广播 START；
 * 2. 实时转发双方得分与血量变化（STATE -> OPPONENT_STATE）；
 * 3. 双方阵亡（或异常断线）时完成权威胜负裁决并同步推送 GAME_OVER。
 */
public final class BattleMatchmaker {
    private static final int MAX_NAME_LEN = 24;
    private static final int MAX_ROOM_LEN = 16;

    private final AtomicInteger autoRoomSeq = new AtomicInteger(1);
    private final Map<String, Deque<PlayerSession>> quickMatchQueues = new HashMap<>();
    // 仅存放玩家指定房间号的自定义房间；快速匹配房间不写入此表，彻底避免覆盖同名自定义房间。
    private final Map<String, BattleRoom> customRoomsById = new HashMap<>();
    private final Map<PlayerSession, BattleRoom> roomBySession = new HashMap<>();

    /** 已在房间或队列中的连接不能重复申请匹配。 */
    public synchronized void handleJoin(PlayerSession session, BattlePacket packet) {
        if (session.isJoined()) {
            session.sendPacket(BattlePacket.error("当前连接已在匹配或对战中"));
            return;
        }
        String name = sanitizeName(packet.playerName, session.getSessionId());
        String difficulty = CloudRankRecord.normalizeDifficulty(packet.difficulty);
        String requestedRoom = sanitizeRoomId(packet.roomId);

        session.setPlayerName(name);
        session.setDifficulty(difficulty);
        session.setScore(0);
        session.setHp(250);
        session.setAlive(true);
        session.setJoined(true);

        if (requestedRoom == null) {
            enqueueQuickMatch(session, difficulty);
        } else {
            joinNamedRoom(session, requestedRoom, difficulty);
        }
    }

    /** 按难度分队列，依次跳过已断开的连接。找不到对手时，当前玩家加入队尾。 */
    private void enqueueQuickMatch(PlayerSession session, String difficulty) {
        Deque<PlayerSession> queue = quickMatchQueues.computeIfAbsent(difficulty, k -> new ArrayDeque<>());
        PlayerSession waitingPeer = null;
        while (!queue.isEmpty()) {
            PlayerSession candidate = queue.pollFirst();
            if (candidate != null && candidate != session && candidate.isSocketOpen()) {
                waitingPeer = candidate;
                break;
            }
        }
        if (waitingPeer == null) {
            String pendingCode = "QUICK-" + difficulty;
            session.setRoomId(pendingCode);
            queue.addLast(session);
            System.out.println("[SOCKET] 玩家进入快速匹配队列: " + session.getPlayerName()
                    + " (" + difficulty + ")");
            session.sendPacket(BattlePacket.waiting(
                    pendingCode,
                    session.getSessionId(),
                    difficulty,
                    "正在匹配 " + difficultyDisplay(difficulty) + " 模式对手，请稍候…"));
            return;
        }

        String roomId = nextAutoRoomId();
        BattleRoom room = new BattleRoom(roomId, difficulty, waitingPeer, false);
        room.attachSecondPlayer(session);
        waitingPeer.setRoomId(roomId);
        session.setRoomId(roomId);
        roomBySession.put(waitingPeer, room);
        roomBySession.put(session, room);
        broadcastStart(room);
    }

    /** 自动编号要跳过已被自定义房间占用的号码。 */
    private String nextAutoRoomId() {
        String candidate;
        do {
            candidate = "MATCH-" + autoRoomSeq.getAndIncrement();
        } while (customRoomsById.containsKey(candidate));
        return candidate;
    }

    private void joinNamedRoom(PlayerSession session, String roomId, String difficulty) {
        BattleRoom existing = customRoomsById.get(roomId);
        if (existing != null && existing.getState() == BattleRoom.State.WAITING) {
            if (!existing.getPlayer1().isSocketOpen()) {
                customRoomsById.remove(roomId, existing);
                roomBySession.remove(existing.getPlayer1());
                existing = null;
            }
        }
        if (existing == null) {
            BattleRoom room = new BattleRoom(roomId, difficulty, session, true);
            session.setRoomId(roomId);
            customRoomsById.put(roomId, room);
            roomBySession.put(session, room);
            System.out.println("[SOCKET] 创建等待房间: " + roomId + " by " + session.getPlayerName()
                    + " (" + difficulty + ")");
            session.sendPacket(BattlePacket.waiting(
                    roomId,
                    session.getSessionId(),
                    difficulty,
                    "已进入房间 " + roomId + "（" + difficultyDisplay(difficulty) + "），等待对手加入…"));
            return;
        }
        if (existing.getState() != BattleRoom.State.WAITING || existing.isFull()) {
            session.setJoined(false);
            session.sendPacket(BattlePacket.error("房间 " + roomId + " 已满，请更换房间号"));
            return;
        }
        // 第二位玩家加入指定房间时，统一采用房主创建的难度。
        session.setDifficulty(existing.getDifficulty());
        session.setRoomId(roomId);
        existing.attachSecondPlayer(session);
        roomBySession.put(session, existing);
        broadcastStart(existing);
    }

    /** 分别发送 START，两人收到相同的房间号和难度，各自看到对方的昵称。 */
    private void broadcastStart(BattleRoom room) {
        PlayerSession p1 = room.getPlayer1();
        PlayerSession p2 = room.getPlayer2();
        System.out.println("[SOCKET] 房间 " + room.getRoomId() + " 配对成功，广播 START: "
                + p1.getPlayerName() + " vs " + p2.getPlayerName()
                + " (" + room.getDifficulty() + ")");
        p1.sendPacket(BattlePacket.start(
                room.getRoomId(), room.getDifficulty(),
                p1.getSessionId(), p1.getPlayerName(), p2.getPlayerName()));
        p2.sendPacket(BattlePacket.start(
                room.getRoomId(), room.getDifficulty(),
                p2.getSessionId(), p2.getPlayerName(), p1.getPlayerName()));
    }

    /** 只接收存活玩家的 STATE，避免迟到的状态包改写阵亡时的最终分数。 */
    public synchronized void handleState(PlayerSession session, BattlePacket packet) {
        BattleRoom room = roomBySession.get(session);
        if (room == null || room.getState() != BattleRoom.State.PLAYING || !session.isAlive()) {
            return;
        }
        if (packet.score != null) {
            session.setScore(packet.score);
        }
        if (packet.hp != null) {
            session.setHp(packet.hp);
        }
        boolean stillAlive = packet.alive == null ? session.getHp() > 0 : packet.alive;
        if (!stillAlive) {
            handleDead(session, packet);
            return;
        }
        PlayerSession opponent = room.getOpponent(session);
        if (opponent != null && opponent.isSocketOpen()) {
            opponent.sendPacket(BattlePacket.opponentState(
                    session.getPlayerName(), session.getScore(), session.getHp(), true));
        }
    }

    /** 先阵亡的玩家继续接收对手分数，等双方都结束才一起结算。 */
    public synchronized void handleDead(PlayerSession session, BattlePacket packet) {
        BattleRoom room = roomBySession.get(session);
        if (room == null || room.getState() != BattleRoom.State.PLAYING) {
            return;
        }
        if (!session.isAlive()) {
            return;
        }
        if (packet.score != null) {
            session.setScore(packet.score);
        }
        session.setHp(0);
        session.setAlive(false);

        PlayerSession opponent = room.getOpponent(session);
        System.out.println("[SOCKET] 房间 " + room.getRoomId() + " 玩家阵亡: "
                + session.getPlayerName() + " finalScore=" + session.getScore());

        if (room.isBothDead()) {
            settleRoom(room);
            return;
        }
        if (opponent != null && opponent.isSocketOpen()) {
            opponent.sendPacket(BattlePacket.opponentDead(
                    session.getPlayerName(), session.getScore(), false, "对手已阵亡"));
        }
        if (opponent != null && session.isSocketOpen()) {
            session.sendPacket(BattlePacket.waitingOpponentFinish(
                    session.getScore(), opponent.getPlayerName(),
                    opponent.getScore(), opponent.getHp()));
        }
    }

    /** 主动退出和意外断线共用清理流程，保留玩家最后上报的分数。 */
    public synchronized void handleDisconnect(PlayerSession session) {
        session.markDisconnected();
        // 先从快速匹配队列移除（若在排队中）。
        for (Deque<PlayerSession> queue : quickMatchQueues.values()) {
            queue.remove(session);
        }

        BattleRoom room = roomBySession.remove(session);
        if (room == null) {
            return;
        }
        if (room.getState() == BattleRoom.State.WAITING) {
            if (room.isCustomRoom()) {
                customRoomsById.remove(room.getRoomId(), room);
            }
            System.out.println("[SOCKET] 等待中的玩家离开，解散房间: " + room.getRoomId());
            return;
        }
        if (room.getState() != BattleRoom.State.PLAYING) {
            return;
        }

        PlayerSession opponent = room.getOpponent(session);
        boolean wasAlive = session.isAlive();
        // 仅记录存活时离开的玩家，保留已经上报的阵亡结果。
        if (wasAlive) {
            room.recordLiveDisconnect();
        }
        session.setAlive(false);
        session.setHp(0);
        System.out.println("[SOCKET] 房间 " + room.getRoomId() + " 玩家断开连接: "
                + session.getPlayerName() + " (score=" + session.getScore() + ")");

        if (opponent == null || !opponent.isSocketOpen()) {
            room.markFinishedIfPlaying();
            if (room.isCustomRoom()) {
                customRoomsById.remove(room.getRoomId(), room);
            }
            if (opponent != null) {
                roomBySession.remove(opponent);
            }
            return;
        }

        // 若对手也已阵亡，双方均已结束，立即结算；否则通知对手本方离线，对手可继续飞完当前对局。
        if (room.isBothDead()) {
            settleRoom(room);
        } else if (wasAlive) {
            opponent.sendPacket(BattlePacket.opponentDead(
                    session.getPlayerName(), session.getScore(), true, "对手已断开连接"));
        }
    }

    /** 按双方得分分别生成 GAME_OVER。遇到中途断线，仍按最后上报的分数判定胜负。 */
    private void settleRoom(BattleRoom room) {
        if (!room.markFinishedIfPlaying()) {
            return;
        }
        PlayerSession p1 = room.getPlayer1();
        PlayerSession p2 = room.getPlayer2();
        String p1Result = BattleRoom.decideResult(p1.getScore(), p2.getScore());
        String p2Result = BattleRoom.decideResult(p2.getScore(), p1.getScore());
        String reason = room.getSettlementReason();

        System.out.println("[SOCKET] 房间 " + room.getRoomId() + " 结算裁决: "
                + p1.getPlayerName() + "(" + p1.getScore() + ", " + p1Result + ") vs "
                + p2.getPlayerName() + "(" + p2.getScore() + ", " + p2Result + ") reason=" + reason);

        if (p1.isSocketOpen()) {
            p1.sendPacket(BattlePacket.gameOver(
                    room.getRoomId(), room.getDifficulty(),
                    p1.getPlayerName(), p1.getScore(),
                    p2.getPlayerName(), p2.getScore(),
                    p1Result, reason));
        }
        if (p2.isSocketOpen()) {
            p2.sendPacket(BattlePacket.gameOver(
                    room.getRoomId(), room.getDifficulty(),
                    p2.getPlayerName(), p2.getScore(),
                    p1.getPlayerName(), p1.getScore(),
                    p2Result, reason));
        }
        if (room.isCustomRoom()) {
            customRoomsById.remove(room.getRoomId(), room);
        }
        roomBySession.remove(p1);
        roomBySession.remove(p2);
    }

    private static String sanitizeName(String raw, String fallbackId) {
        if (raw == null || raw.isBlank()) {
            return "玩家-" + fallbackId;
        }
        String trimmed = raw.trim();
        return trimmed.length() > MAX_NAME_LEN ? trimmed.substring(0, MAX_NAME_LEN) : trimmed;
    }

    private static String sanitizeRoomId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.trim().toUpperCase(Locale.ROOT);
        return clean.length() > MAX_ROOM_LEN ? clean.substring(0, MAX_ROOM_LEN) : clean;
    }

    private static String difficultyDisplay(String difficulty) {
        if (CloudRankRecord.DIFFICULTY_NORMAL.equals(difficulty)) {
            return "普通";
        }
        if (CloudRankRecord.DIFFICULTY_HARD.equals(difficulty)) {
            return "困难";
        }
        return "简单";
    }
}
