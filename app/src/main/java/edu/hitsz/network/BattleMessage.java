package edu.hitsz.network;

import edu.hitsz.application.GameDifficulty;

/**
 * 双人实时对战 TCP Socket 换行分帧 JSON 报文（与服务端 BattlePacket 协议完全对称）。
 */
public final class BattleMessage {
    public String type;
    public String roomId;
    public String playerId;
    public String playerName;
    public String difficulty;
    public Integer score;
    public Integer hp;
    public Boolean alive;

    public String selfId;
    public String selfName;
    public Integer selfScore;

    public String opponentName;
    public Integer opponentScore;
    public Integer opponentHp;
    public Boolean opponentAlive;
    public Boolean disconnected;

    public String result;
    public String reason;
    public String message;

    public static BattleMessage join(String playerName, GameDifficulty difficulty, String roomId) {
        BattleMessage msg = new BattleMessage();
        msg.type = "JOIN";
        msg.playerName = playerName;
        msg.difficulty = difficulty.name();
        msg.roomId = roomId == null ? "" : roomId.trim();
        return msg;
    }

    public static BattleMessage state(int score, int hp, boolean alive) {
        BattleMessage msg = new BattleMessage();
        msg.type = "STATE";
        msg.score = Math.max(0, score);
        msg.hp = Math.max(0, hp);
        msg.alive = alive;
        return msg;
    }

    public static BattleMessage dead(int finalScore) {
        BattleMessage msg = new BattleMessage();
        msg.type = "DEAD";
        msg.score = Math.max(0, finalScore);
        msg.hp = 0;
        msg.alive = false;
        return msg;
    }

    public static BattleMessage leave() {
        BattleMessage msg = new BattleMessage();
        msg.type = "LEAVE";
        return msg;
    }
}
