package edu.hitsz.application;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowInsets;

import edu.hitsz.aircraft.AbstractEnemy;
import edu.hitsz.aircraft.BossEnemy;
import edu.hitsz.aircraft.EliteEnemy;
import edu.hitsz.aircraft.ElitePlusEnemy;
import edu.hitsz.aircraft.EliteProEnemy;
import edu.hitsz.aircraft.HeroAircraft;
import edu.hitsz.aircraft.MobEnemy;
import edu.hitsz.basic.AbstractFlyingObject;
import edu.hitsz.bullet.BaseBullet;
import edu.hitsz.bullet.EnemyBullet;
import edu.hitsz.music.MusicManager;
import edu.hitsz.observer.BombPropSubject;
import edu.hitsz.observer.FreezePropSubject;
import edu.hitsz.observer.PropSubject;
import edu.hitsz.supply.AbstractSupply;
import edu.hitsz.supply.BloodSupply;
import edu.hitsz.supply.BombSupply;
import edu.hitsz.supply.FirePlusSupply;
import edu.hitsz.supply.FireSupply;
import edu.hitsz.supply.FreezeSupply;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

/**
 * 由 GameActivity 托管的 SurfaceView 场景基类，在独立子线程中以固定步长更新逻辑并渲染（约 25 FPS）。
 * 模板方法模式抽象父类，由 EasyGame、NormalGame、HardGame 重写四个钩子定制刷怪、升级与 Boss 规则。
 */
public abstract class Game extends SurfaceView implements SurfaceHolder.Callback, Runnable {

    private static final String TAG = "AircraftWar";
    private static final double ELITE_PLUS_SUPPLY_PROBABILITY = 0.75;
    private static final double ELITE_PRO_SUPPLY_PROBABILITY = 0.95;
    private static final int SUPPLY_SPEED_Y = 6;

    protected int mobEnemyHp = 25;
    protected int mobEnemySpeedY = 7;
    protected int eliteEnemyHp = 45;
    protected int eliteEnemySpeedY = 7;
    protected int elitePlusEnemyHp = 65;
    protected int elitePlusEnemySpeedY = 5;
    protected int eliteProEnemyHp = 85;
    protected int eliteProEnemySpeedY = 5;
    protected int bossEnemyHp = 280;

    protected int enemyMaxNumber = 5;
    protected int bossScoreThreshold = 1200;
    protected int nextBossScoreThreshold = bossScoreThreshold;

    protected double enemySpawnCycle = 30;
    protected double heroShootCycle = 22;
    protected double enemyShootCycle = 22;

    protected double mobProbability = 0.38;
    protected double eliteProbability = 0.64;
    protected double elitePlusProbability = 0.85;

    private int backGroundTop = 0;
    protected final int timeInterval = 40;

    protected final GameDifficulty difficulty;
    protected final HeroAircraft heroAircraft;
    protected final List<AbstractEnemy> enemyAircrafts;
    protected final List<BaseBullet> heroBullets;
    protected final List<BaseBullet> enemyBullets;
    protected final List<AbstractSupply> supplies;
    private final MusicManager musicManager;
    private final IntConsumer onGameOver;

    protected int score = 0;
    private int enemySpawnCounter = 0;
    private int heroShootCounter = 0;
    private int enemyShootCounter = 0;
    private int gameTimeTick = 0;
    // 游戏线程结束本局后，主线程仍需判断是否要重绘结算画面。
    private volatile boolean gameOverHandled = false;
    private boolean backgroundMusicStarted = false;
    private boolean started = false;
    private boolean heroInitialized = false;
    private int lastWidth = 0;
    private int lastHeight = 0;
    private int safeInsetLeft = 0;
    private int safeInsetTop = 0;
    private int safeInsetRight = 0;

    /** 游戏线程通过回调上报本机状态，具体的 Socket 收发交给联机模块。 */
    public interface StateSyncListener {
        void onStateChanged(int score, int hp);
    }

    private volatile boolean battleMode = false;
    private volatile String opponentName = "";
    private volatile int opponentScore = 0;
    private volatile int opponentHp = 250;
    private volatile boolean opponentAlive = true;
    private volatile boolean opponentDisconnected = false;
    private volatile String battleOverlayTitle = null;
    private volatile String battleOverlaySubtitle = null;
    private volatile StateSyncListener stateSyncListener = null;
    private int lastReportedScore = Integer.MIN_VALUE;
    private int lastReportedHp = Integer.MIN_VALUE;
    private long lastStateSyncTimeMs = 0L;
    private static final long BATTLE_HEARTBEAT_INTERVAL_MS = 500L;

    private SurfaceHolder surfaceHolder;
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // 主线程发出停止信号，绘制线程在每帧开始前检查它。
    private volatile boolean mbLoop = false;
    private boolean surfaceReady = false;
    private boolean activityResumed = false;
    private Thread gameThread;

    public Game(Context context, GameDifficulty difficulty,
                MusicManager musicManager, IntConsumer onGameOver) {
        super(context);
        this.difficulty = difficulty;
        this.musicManager = musicManager;
        this.onGameOver = onGameOver;
        // 英雄机定位和碰撞均依赖贴图尺寸，先由 ImageManager 解码资源，再获取并重置 HeroAircraft 单例。
        ImageManager.initImage(context, difficulty);

        heroAircraft = HeroAircraft.getInstance();
        heroAircraft.resetState();

        enemyAircrafts = new LinkedList<>();
        heroBullets = new LinkedList<>();
        enemyBullets = new LinkedList<>();
        supplies = new LinkedList<>();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 视图挂入窗口后绑定 HeroController 触屏监听与 SurfaceHolder 回调，此时难度子类已完成构造。
        setOnTouchListener(new HeroController(heroAircraft));
        // 主线程取得 SurfaceHolder，游戏线程直接通过它绘制。
        surfaceHolder = getHolder();
        surfaceHolder.addCallback(this);
        setFocusable(true);
    }

    @Override
    protected void onDetachedFromWindow() {
        // 先让 SurfaceView 发出销毁回调并停掉游戏线程，再移除监听。
        super.onDetachedFromWindow();
        surfaceHolder.removeCallback(this);
    }

    @Override
    public boolean performClick() {
        // 手指抬起时由触摸监听器调用，将标准点击事件交给 Android。
        return super.performClick();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        // Surface 重建时复用已解码的贴图，不重置本局已经提升的难度。
        ImageManager.initImage(getContext(), difficulty);
        if (!started) {
            initDifficultyConfig();
            started = true;
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        // 先停绘制线程，避免同一帧用旧坐标绘图、用新窗口尺寸判断边界。
        stopLoop();
        int oldWidth = lastWidth;
        int oldHeight = lastHeight;
        Main.WINDOW_WIDTH = width;
        Main.WINDOW_HEIGHT = height;
        lastWidth = width;
        lastHeight = height;

        ImageManager.setBackgroundImage(getContext(), difficulty);
        ImageManager.scaleBackground(width, height);

        WindowInsets rootInsets = getRootWindowInsets();
        if (rootInsets != null) {
            // 计分文字避开屏幕缺口和系统栏。
            Insets safeInsets = rootInsets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            safeInsetLeft = safeInsets.left;
            safeInsetTop = safeInsets.top;
            safeInsetRight = safeInsets.right;
        }

        int halfW = heroAircraft.getWidth() / 2;
        int halfH = heroAircraft.getHeight() / 2;
        if (!heroInitialized) {
            // 第一次获得真实屏幕尺寸时，按实际尺寸安置英雄机。
            heroAircraft.resetState();
            int clampedX = Math.max(halfW, Math.min(Math.max(halfW, width - halfW), heroAircraft.getLocationX()));
            int clampedY = Math.max(halfH, Math.min(Math.max(halfH, height - halfH), heroAircraft.getLocationY()));
            heroAircraft.setLocation(clampedX, clampedY);
            heroInitialized = true;
        } else if (oldWidth > 0 && oldHeight > 0 && (oldWidth != width || oldHeight != height)) {
            // 按新旧尺寸同比例移动飞行物，延续当前对局。
            float scaleX = (float) width / oldWidth;
            float scaleY = (float) height / oldHeight;
            int scaledX = Math.round(heroAircraft.getLocationX() * scaleX);
            int scaledY = Math.round(heroAircraft.getLocationY() * scaleY);
            int clampedX = Math.max(halfW, Math.min(Math.max(halfW, width - halfW), scaledX));
            int clampedY = Math.max(halfH, Math.min(Math.max(halfH, height - halfH), scaledY));
            heroAircraft.setLocation(clampedX, clampedY);
            scalePositions(enemyAircrafts, scaleX, scaleY, width);
            scalePositions(heroBullets, scaleX, scaleY, width);
            scalePositions(enemyBullets, scaleX, scaleY, width);
            scalePositions(supplies, scaleX, scaleY, width);
        }
        Log.i(TAG, "surfaceChanged " + oldWidth + "x" + oldHeight + " -> " + width + "x" + height
                + ", hero=(" + heroAircraft.getLocationX() + "," + heroAircraft.getLocationY() + ")"
                + ", score=" + score + ", hp=" + heroAircraft.getHp());
        backGroundTop = backGroundTop % Math.max(1, Main.WINDOW_HEIGHT);
        surfaceReady = true;
        startLoopIfReady();
    }

    private void scalePositions(List<? extends AbstractFlyingObject> objects,
                                float scaleX, float scaleY, int width) {
        for (AbstractFlyingObject object : objects) {
            int x = Math.round(object.getLocationX() * scaleX);
            int y = Math.round(object.getLocationY() * scaleY);
            if (object instanceof BossEnemy) {
                // 窗口比 Boss 贴图还窄时，把 Boss 放在水平中央。
                int halfWidth = Math.min(object.getWidth() / 2, width / 2);
                x = Math.max(halfWidth, Math.min(width - halfWidth, x));
            }
            object.setLocation(x, y);
        }
    }

    /** 销毁回调返回后不能再访问这个 Surface，必须先等绘制线程退出。 */
    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        stopLoop();
    }

    public void resumeGame() {
        activityResumed = true;
        startLoopIfReady();
    }

    public void pauseGame() {
        activityResumed = false;
        stopLoop();
        if (gameOverHandled) {
            // 结算弹窗留在前台时可听完结束音，按 Home 则立即静音。
            musicManager.pause();
        }
    }

    /** 等待对手或恢复结算页时，只显示最后一帧，不再计分或发送状态。 */
    public void showFinishedScore(int finalScore) {
        if (!gameOverHandled) {
            stopLoop();
        }
        score = finalScore;
        gameOverHandled = true;
        redrawCanvasIfOver();
    }

    /** 启用双人实时对战模式：在画布右上角实时渲染对手得分与血量，并回传本方得分/血量变化。 */
    public void enableBattleMode(String opponentName, StateSyncListener syncListener) {
        this.battleMode = true;
        this.opponentName = opponentName == null ? "对手" : opponentName;
        this.stateSyncListener = syncListener;
        this.lastReportedScore = Integer.MIN_VALUE;
        this.lastReportedHp = Integer.MIN_VALUE;
        this.lastStateSyncTimeMs = 0L;
    }

    /** 主线程或网络回调更新对手实时得分与存活状态。 */
    public void updateOpponentState(String opponentName, int score, int hp,
                                    boolean alive, boolean disconnected) {
        if (opponentName != null && !opponentName.isBlank()) {
            this.opponentName = opponentName;
        }
        this.opponentScore = Math.max(0, score);
        this.opponentHp = Math.max(0, hp);
        this.opponentAlive = alive;
        this.opponentDisconnected = disconnected;
        redrawCanvasIfOver();
    }

    /** 收到服务端最终裁决后更新画布终局遮罩文字。 */
    public void setBattleFinalOverlay(String title, String subtitle) {
        this.battleOverlayTitle = title;
        this.battleOverlaySubtitle = subtitle;
        redrawCanvasIfOver();
    }

    public int getCurrentScore() {
        return score;
    }

    /** 本方已阵亡停止循环后，若对手分数仍继续变化，单独重绘一帧以实时刷新对手 HUD。 */
    public void redrawCanvasIfOver() {
        if (gameOverHandled && surfaceReady && surfaceHolder != null) {
            draw();
        }
    }

    /** onResume 和 surfaceChanged 的先后顺序不固定，两者都就绪后才启动一个绘制线程。 */
    private void startLoopIfReady() {
        if (gameOverHandled) {
            // 已结束的对局只恢复结算画面，不重开游戏线程。
            if (surfaceReady) {
                draw();
            }
            return;
        }
        if (surfaceReady && activityResumed && gameThread == null) {
            if (!backgroundMusicStarted) {
                musicManager.loop(MusicManager.BGM, MusicManager.BGM_PATH);
                backgroundMusicStarted = true;
            }
            musicManager.resume();
            mbLoop = true;
            gameThread = new Thread(this, "GameThread");
            Log.i(TAG, "GameThread started");
            gameThread.start();
        }
    }

    private void stopLoop() {
        mbLoop = false;
        if (gameThread != null) {
            // interrupt 唤醒休眠并 join 等待旧线程退出，防止画布销毁后继续绘制报错。
            gameThread.interrupt();
            try {
                gameThread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            gameThread = null;
            Log.i(TAG, "GameThread stopped");
        }
        if (!gameOverHandled) {
            // 结算时已经停掉配乐，保留刚触发的游戏结束音效。
            musicManager.pause();
        }
    }

    @Override
    public void run() {
        while (mbLoop) {
            long startTime = System.currentTimeMillis();
            if (!gameOverHandled) {
                // 在游戏线程中先更新一帧，再交给 Canvas 绘制，界面操作由 Activity 接手。
                gameTimeTick++;
                spawnEnemyAction();
                shootAction();
                bulletsMoveAction();
                aircraftsMoveAction();
                suppliesMoveAction();
                crashCheckAction();
                increaseDifficultyIfNeeded();
                postProcessAction();
                checkResultAction();
                syncBattleStateIfNeeded();
            }
            draw();
            if (gameOverHandled) {
                mbLoop = false;
                break;
            }
            long costTime = System.currentTimeMillis() - startTime;
            // 扣除本帧耗时以维持固定刷新间隔，最小睡眠 5ms 避免忙等。
            long sleepTime = Math.max(5, timeInterval - costTime);
            try {
                Thread.sleep(sleepTime);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    protected abstract void initDifficultyConfig();

    protected abstract void increaseDifficultyIfNeeded();

    protected abstract boolean canCreateBoss();

    protected abstract void afterBossCreated();

    protected void spawnEnemyAction() {
        enemySpawnCounter++;
        if (enemySpawnCounter < enemySpawnCycle) {
            return;
        }
        enemySpawnCounter = 0;

        if (canCreateBoss() && score >= nextBossScoreThreshold && !hasBossEnemy()) {
            BossEnemy bossEnemy = createBossEnemy();
            enemyAircrafts.add(bossEnemy);
            System.out.println(difficulty.getDisplayName() + "模式：Boss 出场，血量=" + bossEnemy.getHp());
            musicManager.loop(MusicManager.BOSS_BGM, MusicManager.BOSS_BGM_PATH);
            nextBossScoreThreshold += bossScoreThreshold;
            afterBossCreated();
            return;
        }

        if (enemyAircrafts.size() >= enemyMaxNumber) {
            return;
        }
        enemyAircrafts.add(createCommonEnemyAircraft());
    }

    protected void shootAction() {
        heroShootCounter++;
        enemyShootCounter++;

        if (heroShootCounter >= heroShootCycle) {
            heroShootCounter = 0;
            heroBullets.addAll(heroAircraft.shoot());
        }

        if (enemyShootCounter >= enemyShootCycle) {
            enemyShootCounter = 0;
            for (AbstractEnemy enemyAircraft : enemyAircrafts) {
                if (!enemyAircraft.notValid()) {
                    enemyBullets.addAll(enemyAircraft.shoot());
                }
            }
        }
    }

    protected void bulletsMoveAction() {
        for (BaseBullet bullet : heroBullets) {
            bullet.forward();
        }
        for (BaseBullet bullet : enemyBullets) {
            bullet.forward();
        }
    }

    protected void aircraftsMoveAction() {
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            enemyAircraft.forward();
        }
    }

    protected void suppliesMoveAction() {
        for (AbstractSupply supply : supplies) {
            supply.forward();
        }
    }

    /**
     * 碰撞检测：敌机子弹、英雄子弹、敌机撞击、道具拾取。
     */
    protected void crashCheckAction() {
        for (BaseBullet bullet : enemyBullets) {
            if (bullet.notValid()) {
                continue;
            }
            if (heroAircraft.crash(bullet)) {
                // 英雄机和敌机中弹时都用 SoundPool 播放命中音效。
                musicManager.playOnce(MusicManager.BULLET_HIT_PATH);
                heroAircraft.decreaseHp(bullet.getPower());
                bullet.vanish();
            }
        }

        for (BaseBullet bullet : heroBullets) {
            if (bullet.notValid()) {
                continue;
            }
            for (AbstractEnemy enemyAircraft : enemyAircrafts) {
                if (enemyAircraft.notValid()) {
                    continue;
                }
                if (enemyAircraft.crash(bullet)) {
                    musicManager.playOnce(MusicManager.BULLET_HIT_PATH);
                    enemyAircraft.decreaseHp(bullet.getPower());
                    bullet.vanish();
                    if (enemyAircraft.notValid()) {
                        score += enemyAircraft.getScore();
                        supplies.addAll(createSupplies(enemyAircraft));
                    }
                    break;
                }
            }
        }

        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (enemyAircraft.notValid()) {
                continue;
            }
            if (enemyAircraft.crash(heroAircraft) || heroAircraft.crash(enemyAircraft)) {
                enemyAircraft.vanish();
                heroAircraft.decreaseHp(Integer.MAX_VALUE);
            }
        }

        // 致命碰撞已使英雄机失效，本帧不再拾取道具或改变结算分数。
        if (heroAircraft.notValid()) {
            return;
        }
        for (AbstractSupply supply : supplies) {
            if (supply.notValid()) {
                continue;
            }
            if (heroAircraft.crash(supply)) {
                supply.activate(heroAircraft);
                // 拾取炸弹时只播放爆炸声，其他道具共用拾取音效。
                if (supply instanceof BombSupply) {
                    score += triggerBombProp();
                    musicManager.playOnce(MusicManager.BOMB_EXPLOSION_PATH);
                } else {
                    musicManager.playOnce(MusicManager.GET_SUPPLY_PATH);
                    if (supply instanceof FreezeSupply) {
                        triggerFreezeProp();
                    }
                }
                supply.vanish();
            }
        }
    }

    private int triggerBombProp() {
        PropSubject bombSubject = new BombPropSubject();
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (!enemyAircraft.notValid()) {
                bombSubject.addObserver(enemyAircraft);
            }
        }
        for (BaseBullet bullet : enemyBullets) {
            if (!bullet.notValid() && bullet instanceof EnemyBullet) {
                bombSubject.addObserver((EnemyBullet) bullet);
            }
        }
        return bombSubject.notifyObservers();
    }

    private void triggerFreezeProp() {
        PropSubject freezeSubject = new FreezePropSubject();
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (!enemyAircraft.notValid()) {
                freezeSubject.addObserver(enemyAircraft);
            }
        }
        for (BaseBullet bullet : enemyBullets) {
            if (!bullet.notValid() && bullet instanceof EnemyBullet) {
                freezeSubject.addObserver((EnemyBullet) bullet);
            }
        }
        freezeSubject.notifyObservers();
    }

    /**
     * 后处理：删除无效子弹、敌机、道具。
     */
    protected void postProcessAction() {
        // 需在移除前检测 Boss 是否失效，以便在英雄存活时停止 Boss 专属配乐。
        boolean bossInvalid = false;
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (enemyAircraft instanceof BossEnemy && enemyAircraft.notValid()) {
                bossInvalid = true;
                break;
            }
        }
        enemyBullets.removeIf(AbstractFlyingObject::notValid);
        heroBullets.removeIf(AbstractFlyingObject::notValid);
        enemyAircrafts.removeIf(AbstractFlyingObject::notValid);
        supplies.removeIf(AbstractFlyingObject::notValid);
        if (bossInvalid && heroAircraft.getHp() > 0) {
            musicManager.stop(MusicManager.BOSS_BGM);
        }
    }

    protected void checkResultAction() {
        if (heroAircraft.getHp() <= 0 && !gameOverHandled) {
            // 游戏线程只回传分数，由 GameActivity 的 Handler 在主线程显示结算弹窗。
            gameOverHandled = true;
            mbLoop = false;
            musicManager.stopAllLoopMusic();
            musicManager.playOnce(MusicManager.GAME_OVER_PATH);
            Log.i(TAG, "Game Over! Score = " + score);
            onGameOver.accept(score);
        }
    }

    /** 阵亡后由页面单独上报 DEAD 和最终分数，不再发送普通状态。 */
    private void syncBattleStateIfNeeded() {
        if (!battleMode || gameOverHandled) {
            return;
        }
        StateSyncListener listener = this.stateSyncListener;
        if (listener == null) {
            return;
        }
        int currentHp = heroAircraft.getHp();
        long now = System.currentTimeMillis();
        // 分数或血量变化时立即同步，其余情况约每 500ms 同步一次心跳状态。
        if (score != lastReportedScore || currentHp != lastReportedHp
                || now - lastStateSyncTimeMs >= BATTLE_HEARTBEAT_INTERVAL_MS) {
            lastReportedScore = score;
            lastReportedHp = currentHp;
            lastStateSyncTimeMs = now;
            listener.onStateChanged(score, currentHp);
        }
    }

    /** 游戏线程的常规绘制和主线程的结算重绘共用一个 Surface，不能同时操作画布。 */
    protected void draw() {
        SurfaceHolder holder = surfaceHolder;
        synchronized (holder) {
            // lockCanvas 取画布，finally 中 unlockCanvasAndPost 提交并释放画布。
            Canvas canvas = holder.lockCanvas();
            if (canvas == null) {
                return;
            }
            try {
                Bitmap bg = ImageManager.BACKGROUND_IMAGE;
                if (bg != null) {
                    // 上下拼接两张背景，滚过一屏后回到起点。
                    canvas.drawBitmap(bg, 0, this.backGroundTop - Main.WINDOW_HEIGHT, null);
                    canvas.drawBitmap(bg, 0, this.backGroundTop, null);
                    if (!gameOverHandled) {
                        this.backGroundTop += 2;
                        if (this.backGroundTop >= Main.WINDOW_HEIGHT) {
                            this.backGroundTop = 0;
                        }
                    }
                }

                paintImageWithPositionRevised(canvas, enemyBullets);
                paintImageWithPositionRevised(canvas, heroBullets);
                paintImageWithPositionRevised(canvas, enemyAircrafts);
                paintImageWithPositionRevised(canvas, supplies);

                if (ImageManager.HERO_IMAGE != null) {
                    canvas.drawBitmap(
                            ImageManager.HERO_IMAGE,
                            heroAircraft.getLocationX() - ImageManager.HERO_IMAGE.getWidth() / 2f,
                            heroAircraft.getLocationY() - ImageManager.HERO_IMAGE.getHeight() / 2f,
                            null
                    );
                }

                paintScoreAndLife(canvas);

                if (gameOverHandled) {
                    paintGameOver(canvas);
                }
            } finally {
                holder.unlockCanvasAndPost(canvas);
            }
        }
    }

    private void paintImageWithPositionRevised(Canvas g, List<? extends AbstractFlyingObject> objects) {
        if (objects.isEmpty()) {
            return;
        }

        for (AbstractFlyingObject object : objects) {
            Bitmap image = object.getImage();
            if (image == null) {
                continue;
            }
            // 飞行物存的是中心坐标，drawBitmap 需要左上角坐标。
            g.drawBitmap(
                    image,
                    object.getLocationX() - image.getWidth() / 2f,
                    object.getLocationY() - image.getHeight() / 2f,
                    null
            );
        }
    }

    /** 对战时缩小字号，左右两侧分别显示本方和对手的实时状态。 */
    private void paintScoreAndLife(Canvas g) {
        int minDim = Math.min(Main.WINDOW_WIDTH, Main.WINDOW_HEIGHT);
        float textSize = battleMode
                ? Math.max(30f, minDim * 0.042f)
                : Math.max(36f, minDim * 0.05f);
        float x = Math.max(24f, safeInsetLeft + 24f);
        float topY = Math.max(safeInsetTop + textSize + 12f, Main.WINDOW_HEIGHT * 0.06f);
        float y = topY;
        mPaint.setColor(Color.RED);
        mPaint.setTypeface(Typeface.DEFAULT_BOLD);
        mPaint.setTextSize(textSize);
        mPaint.setTextAlign(Paint.Align.LEFT);
        String modeLabel = battleMode
                ? difficulty.getDisplayName() + "(对战)"
                : difficulty.getDisplayName();
        g.drawText("MODE: " + modeLabel, x, y, mPaint);
        y += textSize * 1.25f;
        g.drawText("SCORE: " + this.score, x, y, mPaint);
        y += textSize * 1.25f;
        g.drawText("LIFE: " + (gameOverHandled ? 0 : heroAircraft.getHp()), x, y, mPaint);

        if (battleMode) {
            float rightX = Main.WINDOW_WIDTH - Math.max(24f, safeInsetRight + 24f);
            float ry = topY;
            mPaint.setTextAlign(Paint.Align.RIGHT);
            mPaint.setColor(Color.rgb(120, 230, 255));
            g.drawText("对手: " + shortenName(opponentName), rightX, ry, mPaint);
            ry += textSize * 1.25f;
            mPaint.setColor(Color.rgb(255, 224, 112));
            g.drawText("对手得分: " + opponentScore, rightX, ry, mPaint);
            ry += textSize * 1.25f;
            if (opponentAlive) {
                mPaint.setColor(Color.rgb(120, 230, 255));
                g.drawText("对手生命: " + opponentHp, rightX, ry, mPaint);
            } else {
                mPaint.setColor(Color.rgb(255, 160, 96));
                g.drawText(opponentDisconnected ? "对手已离线" : "对手已阵亡", rightX, ry, mPaint);
            }
            mPaint.setTextAlign(Paint.Align.LEFT);
        }
    }

    private static String shortenName(String name) {
        if (name == null || name.isBlank()) {
            return "对手";
        }
        return name.length() > 8 ? name.substring(0, 7) + "…" : name;
    }

    /** 联机时本方阵亡后先显示等待提示，收到服务端结算结果再显示胜负。 */
    private void paintGameOver(Canvas g) {
        int minDim = Math.min(Main.WINDOW_WIDTH, Main.WINDOW_HEIGHT);
        mPaint.setColor(Color.argb(180, 0, 0, 0));
        g.drawRect(0, Main.WINDOW_HEIGHT * 0.39f, Main.WINDOW_WIDTH, Main.WINDOW_HEIGHT * 0.61f, mPaint);
        mPaint.setColor(Color.WHITE);
        mPaint.setTypeface(Typeface.DEFAULT_BOLD);
        mPaint.setTextAlign(Paint.Align.CENTER);
        if (battleMode) {
            String title = battleOverlayTitle != null ? battleOverlayTitle : "已阵亡 · 等待对手结束";
            String subtitle = battleOverlaySubtitle != null
                    ? battleOverlaySubtitle
                    : "我方: " + this.score + "  |  对手: " + opponentScore;
            mPaint.setTextSize(Math.max(40f, minDim * 0.065f));
            g.drawText(title, Main.WINDOW_WIDTH / 2f, Main.WINDOW_HEIGHT * 0.48f, mPaint);
            mPaint.setTextSize(Math.max(32f, minDim * 0.048f));
            g.drawText(subtitle, Main.WINDOW_WIDTH / 2f, Main.WINDOW_HEIGHT * 0.55f, mPaint);
        } else {
            mPaint.setTextSize(Math.max(48f, minDim * 0.08f));
            g.drawText("GAME OVER", Main.WINDOW_WIDTH / 2f, Main.WINDOW_HEIGHT * 0.48f, mPaint);
            mPaint.setTextSize(Math.max(36f, minDim * 0.055f));
            g.drawText("SCORE: " + this.score, Main.WINDOW_WIDTH / 2f, Main.WINDOW_HEIGHT * 0.55f, mPaint);
        }
        mPaint.setTextAlign(Paint.Align.LEFT);
    }

    protected AbstractEnemy createCommonEnemyAircraft() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double probability = random.nextDouble();
        if (probability < mobProbability) {
            return new MobEnemy(
                    randomLocationX(ImageManager.MOB_ENEMY_IMAGE.getWidth()),
                    randomLocationY(ImageManager.MOB_ENEMY_IMAGE.getHeight()),
                    0,
                    mobEnemySpeedY,
                    mobEnemyHp
            );
        }
        if (probability < eliteProbability) {
            return new EliteEnemy(
                    randomLocationX(ImageManager.ELITE_ENEMY_IMAGE.getWidth()),
                    randomLocationY(ImageManager.ELITE_ENEMY_IMAGE.getHeight()),
                    0,
                    eliteEnemySpeedY,
                    eliteEnemyHp
            );
        }
        if (probability < elitePlusProbability) {
            return new ElitePlusEnemy(
                    randomLocationX(ImageManager.ELITE_PLUS_ENEMY_IMAGE.getWidth()),
                    randomLocationY(ImageManager.ELITE_PLUS_ENEMY_IMAGE.getHeight()),
                    randomSideSpeed(),
                    elitePlusEnemySpeedY,
                    elitePlusEnemyHp
            );
        }
        return new EliteProEnemy(
                randomLocationX(ImageManager.ELITE_PRO_ENEMY_IMAGE.getWidth()),
                randomLocationY(ImageManager.ELITE_PRO_ENEMY_IMAGE.getHeight()),
                randomSideSpeed(),
                eliteProEnemySpeedY,
                eliteProEnemyHp
        );
    }

    protected BossEnemy createBossEnemy() {
        return new BossEnemy(
                Main.WINDOW_WIDTH / 2,
                ImageManager.BOSS_ENEMY_IMAGE.getHeight(),
                randomSideSpeed(),
                0,
                bossEnemyHp
        );
    }

    protected boolean hasBossEnemy() {
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (!enemyAircraft.notValid() && enemyAircraft instanceof BossEnemy) {
                return true;
            }
        }
        return false;
    }

    protected boolean isDifficultyUpdateTime() {
        int updatePeriodTicks = 10_000 / timeInterval;
        return gameTimeTick > 0 && gameTimeTick % updatePeriodTicks == 0;
    }

    protected void speedUpCurrentEnemies(int deltaY) {
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (!(enemyAircraft instanceof BossEnemy) && !enemyAircraft.notValid()) {
                // 难度提升作用于原速，临时减速结束后仍能恢复到提速后的值。
                int speedY = enemyAircraft.getBaseSpeedY();
                if (speedY > 0) {
                    enemyAircraft.setSpeedY(speedY + deltaY);
                }
            }
        }
    }

    protected int getGameTimeSeconds() {
        return gameTimeTick * timeInterval / 1000;
    }

    private List<AbstractSupply> createSupplies(AbstractEnemy enemyAircraft) {
        List<AbstractSupply> droppedSupplies = new ArrayList<>();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int locationX = enemyAircraft.getLocationX();
        int locationY = enemyAircraft.getLocationY();

        if (enemyAircraft instanceof ElitePlusEnemy) {
            if (random.nextDouble() < ELITE_PLUS_SUPPLY_PROBABILITY) {
                droppedSupplies.add(createRandomElitePlusSupply(locationX, locationY));
            }
            return droppedSupplies;
        }

        if (enemyAircraft instanceof EliteProEnemy) {
            if (random.nextDouble() < ELITE_PRO_SUPPLY_PROBABILITY) {
                droppedSupplies.add(createRandomEliteProSupply(locationX, locationY));
            }
            return droppedSupplies;
        }

        if (enemyAircraft instanceof BossEnemy) {
            for (int i = 0; i < 3; i++) {
                droppedSupplies.add(createRandomEliteProSupply(locationX, locationY));
            }
        }
        return droppedSupplies;
    }

    private int randomLocationX(int objectWidth) {
        // 分屏后窗口可能比贴图还窄，随机区间的上界至少要比下界大 1。
        int minX = objectWidth / 2;
        int maxX = Math.max(minX + 1, Main.WINDOW_WIDTH - objectWidth / 2);
        return ThreadLocalRandom.current().nextInt(minX, maxX);
    }

    private int randomLocationY(int objectHeight) {
        return ThreadLocalRandom.current().nextInt(
                objectHeight / 2,
                Math.max(objectHeight / 2 + 1, (int) (Main.WINDOW_HEIGHT * 0.06))
        );
    }

    protected int randomSideSpeed() {
        return ThreadLocalRandom.current().nextBoolean() ? 3 : -3;
    }

    private AbstractSupply createRandomElitePlusSupply(int locationX, int locationY) {
        int supplyType = ThreadLocalRandom.current().nextInt(4);
        if (supplyType == 0) {
            return new BloodSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        if (supplyType == 1) {
            return new FireSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        if (supplyType == 2) {
            return new FirePlusSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        return new BombSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
    }

    private AbstractSupply createRandomEliteProSupply(int locationX, int locationY) {
        int supplyType = ThreadLocalRandom.current().nextInt(5);
        if (supplyType == 0) {
            return new BloodSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        if (supplyType == 1) {
            return new FireSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        if (supplyType == 2) {
            return new FirePlusSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        if (supplyType == 3) {
            return new BombSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
        }
        return new FreezeSupply(locationX, locationY, 0, SUPPLY_SPEED_Y);
    }
}
