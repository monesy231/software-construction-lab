package edu.hitsz.aircraft;

import edu.hitsz.application.Main;
import edu.hitsz.strategy.CircleShootStrategy;

/**
 * Boss 敌机。
 */
public class BossEnemy extends AbstractEnemy {

    public BossEnemy(int locationX, int locationY, int speedX, int speedY, int hp) {
        super(locationX, locationY, speedX, speedY, hp);
        // Boss 以自身为中心发射一圈子弹。
        shootNum = 25;
        power = 25;
        shootStrategy = new CircleShootStrategy();
    }

    @Override
    public void forward() {
        // 用贴图半宽判定反弹边界，让整架 Boss 留在屏幕内。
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
        // Boss 免疫炸弹与冰冻道具效果。
        System.out.println("Boss 敌机不受炸弹影响");
        return 0;
    }

    @Override
    public void onFreeze() {
        System.out.println("Boss 敌机不受冰冻影响");
    }
}
