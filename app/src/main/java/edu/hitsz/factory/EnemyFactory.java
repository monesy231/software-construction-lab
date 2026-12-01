package edu.hitsz.factory;
import edu.hitsz.aircraft.AbstractEnemy;
import edu.hitsz.application.Main;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 工厂方法模式抽象工厂基类，由各子类决定具体机型与固定初始属性。
 * 当前 Game 为按难度递增动态血量与速度而直接实例化敌机，未调用本工厂族。
 */
public abstract class EnemyFactory {

    protected final ThreadLocalRandom random = ThreadLocalRandom.current();

    protected int randomLocationX(int objectWidth) {
        // 坐标是贴图中心，两边各留半张贴图的宽度。
        return random.nextInt(objectWidth / 2, Main.WINDOW_WIDTH - objectWidth / 2);
    }

    protected int randomLocationY(int objectHeight) {
        return random.nextInt(objectHeight / 2, Math.max(objectHeight / 2 + 1, (int) (Main.WINDOW_HEIGHT * 0.06)));
    }

    protected int randomSideSpeed() {
        return random.nextBoolean() ? 3 : -3;
    }

    public abstract AbstractEnemy createEnemy();
}
