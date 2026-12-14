package edu.hitsz.network;

import edu.hitsz.application.GameDifficulty;

/**
 * 托管 BattleLobbyActivity -> GameActivity 交接期间的活动 Socket 会话与缓存事件，
 * 避免页面切换瞬间丢失服务端推送的对手得分或结算报文。
 */
public final class BattleSessionHolder implements BattleSocketClient.Listener {
    private static final BattleSessionHolder INSTANCE = new BattleSessionHolder();

    private BattleSocketClient client;
    private String roomId;
    private GameDifficulty difficulty;
    private String selfName;
    private String opponentName;

    private int opponentScore;
    private int opponentHp = 250;
    private boolean opponentAlive = true;
    private boolean opponentDisconnected;
    private String opponentStatusMessage;

    // 切换页面时仍可能收到消息。若结算后紧接着断线，绑定新页面时优先交付结算结果。
    private BattleMessage pendingBattleOver;
    private String pendingDisconnectReason;
    private Integer waitingScore;
    private BattleSocketClient.Listener activeListener;

    private BattleSessionHolder() {
    }

    public static BattleSessionHolder getInstance() {
        return INSTANCE;
    }

    /** 在收到 START 后由大厅页面交接已建立的 Socket 连接与开局元数据。 */
    public synchronized void startSession(BattleSocketClient client,
                                          String roomId,
                                          GameDifficulty difficulty,
                                          String selfName,
                                          String opponentName) {
        clearSession();
        this.client = client;
        this.roomId = roomId;
        this.difficulty = difficulty;
        this.selfName = selfName;
        this.opponentName = opponentName;
        this.opponentScore = 0;
        this.opponentHp = 250;
        this.opponentAlive = true;
        this.opponentDisconnected = false;
        this.opponentStatusMessage = null;
        this.pendingBattleOver = null;
        this.pendingDisconnectReason = null;
        if (client != null) {
            client.setListener(this);
        }
    }

    public synchronized boolean hasActiveSession() {
        return client != null;
    }

    public synchronized String getRoomId() {
        return roomId;
    }

    public synchronized GameDifficulty getDifficulty() {
        return difficulty == null ? GameDifficulty.NORMAL : difficulty;
    }

    public synchronized String getSelfName() {
        return selfName == null ? "我方" : selfName;
    }

    public synchronized String getOpponentName() {
        return opponentName == null ? "对手" : opponentName;
    }

    public synchronized int getOpponentScore() {
        return opponentScore;
    }

    public synchronized int getOpponentHp() {
        return opponentHp;
    }

    public synchronized boolean isOpponentAlive() {
        return opponentAlive;
    }

    public synchronized boolean isOpponentDisconnected() {
        return opponentDisconnected;
    }

    /** 由 GameActivity 绑定实时回调，并立即补发交接窗口内到达的最新状态或结算事件。 */
    public synchronized void attachListener(BattleSocketClient.Listener listener) {
        this.activeListener = listener;
        if (listener == null) {
            return;
        }
        listener.onOpponentState(getOpponentName(), opponentScore, opponentHp,
                opponentAlive, opponentDisconnected, opponentStatusMessage);
        if (pendingBattleOver != null) {
            listener.onBattleOver(pendingBattleOver);
        } else if (pendingDisconnectReason != null) {
            listener.onDisconnected(pendingDisconnectReason);
        } else if (waitingScore != null) {
            // 重新绑定时要同时恢复本方阵亡状态和对手的最新比分。
            listener.onWaitingOpponentFinish(waitingScore, getOpponentName(), opponentScore, opponentHp);
        }
    }

    /** 只有原页面仍在接收事件时才解绑，避免旧页面销毁时移除新页面的监听器。 */
    public synchronized void detachListener(BattleSocketClient.Listener listener) {
        if (this.activeListener == listener) {
            this.activeListener = null;
        }
    }

    public synchronized void sendState(int score, int hp, boolean alive) {
        if (client != null) {
            client.sendState(score, hp, alive);
        }
    }

    public synchronized void sendDead(int finalScore) {
        waitingScore = finalScore;
        if (client != null) {
            client.sendDead(finalScore);
        }
    }

    /** 断开连接并清除待处理事件，下一局的房间和分数由 startSession 重新初始化。 */
    public synchronized void clearSession() {
        if (client != null) {
            client.setListener(null);
            client.disconnect();
            client = null;
        }
        activeListener = null;
        waitingScore = null;
        pendingBattleOver = null;
        pendingDisconnectReason = null;
    }

    /** 持锁更新缓存，释放锁后再通知界面，避免在锁内执行页面逻辑。 */
    @Override
    public void onOpponentState(String opponentName, int opponentScore, int opponentHp,
                                boolean opponentAlive, boolean disconnected, String message) {
        BattleSocketClient.Listener listener;
        synchronized (this) {
            if (opponentName != null && !opponentName.isBlank()) {
                this.opponentName = opponentName;
            }
            this.opponentScore = opponentScore;
            this.opponentHp = opponentHp;
            this.opponentAlive = opponentAlive;
            this.opponentDisconnected = disconnected;
            this.opponentStatusMessage = message;
            listener = this.activeListener;
        }
        if (listener != null) {
            listener.onOpponentState(this.opponentName, opponentScore, opponentHp,
                    opponentAlive, disconnected, message);
        }
    }

    @Override
    public void onWaitingOpponentFinish(int selfScore, String opponentName,
                                        int opponentScore, int opponentHp) {
        BattleSocketClient.Listener listener;
        synchronized (this) {
            waitingScore = selfScore;
            if (opponentName != null && !opponentName.isBlank()) {
                this.opponentName = opponentName;
            }
            this.opponentScore = opponentScore;
            this.opponentHp = opponentHp;
            this.opponentAlive = true;
            listener = this.activeListener;
        }
        if (listener != null) {
            listener.onWaitingOpponentFinish(selfScore, this.opponentName, opponentScore, opponentHp);
        }
    }

    @Override
    public void onBattleOver(BattleMessage result) {
        BattleSocketClient.Listener listener;
        synchronized (this) {
            this.pendingBattleOver = result;
            if (result != null && result.opponentScore != null) {
                this.opponentScore = result.opponentScore;
                this.opponentHp = 0;
                this.opponentAlive = false;
            }
            listener = this.activeListener;
        }
        if (listener != null) {
            listener.onBattleOver(result);
        }
    }

    @Override
    public void onError(String message) {
        BattleSocketClient.Listener listener;
        synchronized (this) {
            listener = this.activeListener;
        }
        if (listener != null) {
            listener.onError(message);
        }
    }

    @Override
    public void onDisconnected(String reason) {
        BattleSocketClient.Listener listener;
        synchronized (this) {
            this.pendingDisconnectReason = reason;
            listener = this.activeListener;
        }
        if (listener != null) {
            listener.onDisconnected(reason);
        }
    }
}
