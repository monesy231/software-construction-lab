package edu.hitsz.server.socket;

/**
 * 双人实时对战 TCP Socket 换行分帧 JSON 报文实体（一行一帧，发端 println / 收端 readLine）。
 */
public final class BattlePacket {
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

    public static BattlePacket waiting(String roomId, String playerId, String difficulty, String message) {
        BattlePacket p = new BattlePacket();
        p.type = "WAITING";
        p.roomId = roomId;
        p.playerId = playerId;
        p.difficulty = difficulty;
        p.message = message;
        return p;
    }

    public static BattlePacket start(String roomId, String difficulty,
                                     String selfId, String selfName, String opponentName) {
        BattlePacket p = new BattlePacket();
        p.type = "START";
        p.roomId = roomId;
        p.difficulty = difficulty;
        p.selfId = selfId;
        p.selfName = selfName;
        p.opponentName = opponentName;
        p.opponentScore = 0;
        p.opponentHp = 250;
        p.opponentAlive = true;
        return p;
    }

    public static BattlePacket opponentState(String opponentName, int score, int hp, boolean alive) {
        BattlePacket p = new BattlePacket();
        p.type = "OPPONENT_STATE";
        p.opponentName = opponentName;
        p.opponentScore = score;
        p.opponentHp = hp;
        p.opponentAlive = alive;
        p.disconnected = false;
        return p;
    }

    /** 对手阵亡和离线都将生命值置零，客户端通过 disconnected 显示不同提示。 */
    public static BattlePacket opponentDead(String opponentName, int finalScore,
                                            boolean disconnected, String message) {
        BattlePacket p = new BattlePacket();
        p.type = "OPPONENT_DEAD";
        p.opponentName = opponentName;
        p.opponentScore = finalScore;
        p.opponentHp = 0;
        p.opponentAlive = false;
        p.disconnected = disconnected;
        p.message = message;
        return p;
    }

    /** 先阵亡的玩家收到自己的最终分数和对手的当前状态，便于继续观战。 */
    public static BattlePacket waitingOpponentFinish(int selfScore, String opponentName,
                                                     int opponentScore, int opponentHp) {
        BattlePacket p = new BattlePacket();
        p.type = "WAITING_OPPONENT_FINISH";
        p.selfScore = selfScore;
        p.opponentName = opponentName;
        p.opponentScore = opponentScore;
        p.opponentHp = opponentHp;
        p.opponentAlive = true;
        return p;
    }

    /** 每份结算报文都以接收方为本方，result 表示该玩家的胜负。 */
    public static BattlePacket gameOver(String roomId, String difficulty,
                                        String selfName, int selfScore,
                                        String opponentName, int opponentScore,
                                        String result, String reason) {
        BattlePacket p = new BattlePacket();
        p.type = "GAME_OVER";
        p.roomId = roomId;
        p.difficulty = difficulty;
        p.selfName = selfName;
        p.selfScore = selfScore;
        p.opponentName = opponentName;
        p.opponentScore = opponentScore;
        p.result = result;
        p.reason = reason;
        return p;
    }

    public static BattlePacket error(String message) {
        BattlePacket p = new BattlePacket();
        p.type = "ERROR";
        p.message = message;
        return p;
    }
}
