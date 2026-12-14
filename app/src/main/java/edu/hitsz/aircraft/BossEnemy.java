package edu.hitsz.aircraft;

import edu.hitsz.application.Main;
import edu.hitsz.strategy.CircleShootStrategy;

/**
 * Boss 敌机。
 */
public class BossEnemy extends AbstractEnemy {

    public BossEnemy(int locationX, int locationY, int speedX, int speedY, int hp) {
        super(locationX, locationY, speedX, speedY, hp);
        // 构造时直接初始化字段，避免调用子类可重写的 setter。射击方向沿用父类的默认值。
        shootNum = 25;
        power = 25;
        shootStrategy = new CircleShootStrategy();
    }

    @Override
    public void forward() {
        locationX += speedX;
        int halfW = getWidth() / 2;
        if (locationX <= halfW || locationX >= Main.WINDOW_WIDTH - halfW) {
            speedX = -speedX;
            locationX += speedX;
        }
    }

    @Override
    public int getScore() {
        return 120;
    }

    @Override
    public int onBomb() {
        System.out.println("Boss 敌机不受炸弹影响");
        return 0;
    }

    @Override
    public void onFreeze() {
        System.out.println("Boss 敌机不受冰冻影响");
    }
}
