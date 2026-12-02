package edu.hitsz.aircraft;

import edu.hitsz.application.ImageManager;
import edu.hitsz.application.Main;
import edu.hitsz.strategy.CircleShootStrategy;
import edu.hitsz.strategy.ScatterShootStrategy;
import edu.hitsz.strategy.StraightShootStrategy;

/**
 * 英雄飞机（单例模式）：由 Game 复用、HeroController 操控位移、FirePowerRunnable 切换 ShootStrategy 弹道。
 */
public class HeroAircraft extends AbstractAircraft {

    private static HeroAircraft instance;

    // 每次切换火力或重置状态递增版本号，使尚未到期的旧恢复线程失效。
    private int fireVersion = 0;

    private HeroAircraft(int locationX, int locationY, int speedX, int speedY, int hp) {
        super(locationX, locationY, speedX, speedY, hp);
        setStraightShoot();
    }

    public static synchronized HeroAircraft getInstance() {
        // 懒汉式单例 + synchronized，确保在 ImageManager.initImage() 加载贴图后再初始化，避免空指针。
        if (instance == null) {
            instance = new HeroAircraft(
                    Main.WINDOW_WIDTH / 2,
                    Main.WINDOW_HEIGHT - ImageManager.HERO_IMAGE.getHeight(),
                    0,
                    0,
                    250
            );
        }
        return instance;
    }

    public synchronized void resetState() {
        // 新一局沿用对象，并让上一局还在等待的火力恢复任务失效。
        fireVersion++;
        setLocation(
                Main.WINDOW_WIDTH / 2,
                Main.WINDOW_HEIGHT - ImageManager.HERO_IMAGE.getHeight()
        );
        setSpeed(0, 0);
        this.hp = this.maxHp;
        resetValid();
        setStraightShoot();
    }

    public synchronized void setStraightShoot() {
        // 英雄机的子弹向屏幕上方飞行，Y 方向取负值。
        setShootNum(1);
        setPower(50);
        setDirection(-1);
        setShootStrategy(new StraightShootStrategy());
    }

    public synchronized int activateScatterShoot() {
        // 返回本次火力的版本号，供道具线程到期后核对。
        fireVersion++;
        setShootNum(4);
        setPower(50);
        setDirection(-1);
        setShootStrategy(new ScatterShootStrategy());
        return fireVersion;
    }

    public synchronized int activateCircleShoot() {
        fireVersion++;
        setShootNum(15);
        setPower(50);
        setDirection(-1);
        setShootStrategy(new CircleShootStrategy());
        return fireVersion;
    }

    public synchronized void recoverStraightShoot(int version) {
        // 连续捡到道具时，只允许最近一次生效的道具恢复直射。
        if (version == fireVersion) {
            setStraightShoot();
            System.out.println("火力道具结束：英雄机恢复直射状态");
        }
    }

    @Override
    public void forward() {
        // 英雄机由触屏控制，不通过forward函数移动
    }
}
