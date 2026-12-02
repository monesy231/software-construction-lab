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

    // 以下周期字段单位均为帧（tick），每帧间隔 timeInterval = 40ms
    protected double enemySpawnCycle = 30;
    protected double heroShootCycle = 22;
    protected double enemyShootCycle = 22;

    // 敌机类型的累计概率上界：[0, mob) 普通，[mob, elite) 精英，[elite, elitePlus) 精锐，其余为王牌
    protected double mobProbability = 0.38;
    protected double eliteProbability = 0.64;
    protected double elitePlusProbability = 0.85;

    private int backGroundTop = 0;
    // 单帧目标周期 40ms（约 25 FPS）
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
    // volatile 保证游戏线程与主线程之间的可见性，避免重复结算或无法及时退出循环
    private volatile boolean gameOverHandled = false;
    private boolean backgroundMusicStarted = false;
    private boolean started = false;
    private boolean heroInitialized = false;
    private int lastWidth = 0;
    private int lastHeight = 0;
    private int safeInsetLeft = 0;
    private int safeInsetTop = 0;
    private int safeInsetRight = 0;

    // 双人实时得分对战模式状态（单机模式下保持 battleMode = false，零额外开销）。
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
    private volatile boolean mbLoop = false;
    // Activity 已恢复且 Surface 可绘制时才启动游戏线程。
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
        ImageManager.initImage(getContext(), difficulty);
        // 同一局切后台可能重建 Surface，模板方法 initDifficultyConfig() 仅在开局首次执行。
        if (!started) {
            initDifficultyConfig();
            started = true;
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        // 先停线程，再写回 Main.WINDOW_WIDTH/HEIGHT、由 ImageManager 缩放背景并按比例换算飞行物坐标。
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
            musicManager.pause();
        }
    }

    @Override
    public void run() {
        while (mbLoop) {
            long startTime = System.currentTimeMillis();
            if (!gameOverHandled) {
                // 模板方法主流程（40ms ≈ 25 FPS）：顺序执行计时、刷怪、射击、位移、碰撞、递增难度、清理与结算。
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

    /** 模板方法钩子：初始化本难度的周期、血量与概率参数。 */
    protected abstract void initDifficultyConfig();

    /** 模板方法钩子：按需执行随时间递增难度的逻辑。 */
    protected abstract void increaseDifficultyIfNeeded();

    /** 模板方法钩子：返回当前难度是否允许召唤 Boss。 */
    protected abstract boolean canCreateBoss();

    /** 模板方法钩子：Boss 生成后的后续调整（如困难模式递增下一次 Boss 血量）。 */
    protected abstract void afterBossCreated();

    protected void spawnEnemyAction() {
        enemySpawnCounter++;
        if (enemySpawnCounter < enemySpawnCycle) {
            return;
        }
        enemySpawnCounter = 0;

        // 达到分数门槛且场上没有 Boss 时，优先生成 Boss 并切换音乐。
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
        // 玩家和敌机分别计时，达到各自的间隔才发射。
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
                        // 击落才加分，并按敌机种类判定掉落道具。
                        score += enemyAircraft.getScore();
                        supplies.addAll(createSupplies(enemyAircraft));
                    }
                    // 单发子弹仅命中首个相交目标，避免同帧穿透多架敌机。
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
                // 机体相撞判定为直接阵亡。
                heroAircraft.decreaseHp(Integer.MAX_VALUE);
            }
        }

        for (AbstractSupply supply : supplies) {
            if (supply.notValid()) {
                continue;
            }
            if (heroAircraft.crash(supply)) {
                supply.activate(heroAircraft);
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
        // 把当前仍有效的目标加入本次炸弹的观察者列表。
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
        // 广播同一次冰冻事件，各种敌机和子弹自行改变速度。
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
     * 后处理：延迟到帧末批量移除失效对象，避免遍历碰撞列表时并发修改集合。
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
            // 锁定本局结果，经 MusicManager 切结束音效，再通过 onGameOver 回调通知 GameActivity 主线程弹窗。
            gameOverHandled = true;
            mbLoop = false;
            musicManager.stopAllLoopMusic();
            musicManager.playOnce(MusicManager.GAME_OVER_PATH);
            Log.i(TAG, "Game Over! Score = " + score);
            onGameOver.accept(score);
        }
    }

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
        g.drawText("LIFE: " + this.heroAircraft.getHp(), x, y, mPaint);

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
        // 用累计概率区间抽取敌机类型，区间由难度子类设置；为传入动态难度属性，此处直接实例化而未调用 factory 包。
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
        // 每 10 秒（10_000 / 40 = 250 帧）触发一次难度更新。
        int updatePeriodTicks = 10_000 / timeInterval;
        return gameTimeTick > 0 && gameTimeTick % updatePeriodTicks == 0;
    }

    protected void speedUpCurrentEnemies(int deltaY) {
        for (AbstractEnemy enemyAircraft : enemyAircrafts) {
            if (!(enemyAircraft instanceof BossEnemy) && !enemyAircraft.notValid()) {
                // 读取未受冰冻影响的原速 getBaseSpeedY()，避免在静止状态（speedY == 0）下错误叠加。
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
            // Boss 掉落三件道具，沿用王牌敌机的道具池。
            for (int i = 0; i < 3; i++) {
                droppedSupplies.add(createRandomEliteProSupply(locationX, locationY));
            }
        }
        return droppedSupplies;
    }

    private int randomLocationX(int objectWidth) {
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
