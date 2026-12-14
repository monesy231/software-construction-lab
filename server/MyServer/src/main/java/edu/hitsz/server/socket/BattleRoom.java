package edu.hitsz.server.socket;

/**
 * 保存双方玩家和房间状态，供 BattleMatchmaker 转发消息和结算。
 */
public final class BattleRoom {
    public enum State {
        WAITING,
        PLAYING,
        FINISHED
    }

    private final String roomId;
    private final String difficulty;
    private final boolean customRoom;
    private final PlayerSession player1;
    private PlayerSession player2;
    private State state = State.WAITING;
    private boolean playerDisconnectedWhileAlive;

    public BattleRoom(String roomId, String difficulty, PlayerSession host, boolean customRoom) {
        this.roomId = roomId;
        this.difficulty = difficulty;
        this.customRoom = customRoom;
        this.player1 = host;
    }

    public String getRoomId() {
        return roomId;
    }

    public String getDifficulty() {
        return difficulty;
    }

    public boolean isCustomRoom() {
        return customRoom;
    }

    public State getState() {
        return state;
    }

    public PlayerSession getPlayer1() {
        return player1;
    }

    public PlayerSession getPlayer2() {
        return player2;
    }

    public boolean isFull() {
        return player2 != null;
    }

    public void attachSecondPlayer(PlayerSession guest) {
        this.player2 = guest;
        this.state = State.PLAYING;
    }

    public PlayerSession getOpponent(PlayerSession self) {
        if (self == player1) {
            return player2;
        }
        if (self == player2) {
            return player1;
        }
        return null;
    }

    public boolean isBothDead() {
        return player1 != null && player2 != null && !player1.isAlive() && !player2.isAlive();
    }

    /** 记录存活时发生的断线，避免对手稍后结束时丢失断线原因。 */
    void recordLiveDisconnect() {
        playerDisconnectedWhileAlive = true;
    }

    String getSettlementReason() {
        return playerDisconnectedWhileAlive ? "OPPONENT_DISCONNECTED" : "BOTH_DEAD";
    }

    /** 由 BattleMatchmaker 持锁调用，只允许进行中的房间转为结束状态，防止重复结算。 */
    public boolean markFinishedIfPlaying() {
        if (state != State.PLAYING) {
            return false;
        }
        state = State.FINISHED;
        return true;
    }

    public static String decideResult(int selfScore, int opponentScore) {
        if (selfScore > opponentScore) {
            return "WIN";
        }
        if (selfScore < opponentScore) {
            return "LOSE";
        }
        return "DRAW";
    }
}
