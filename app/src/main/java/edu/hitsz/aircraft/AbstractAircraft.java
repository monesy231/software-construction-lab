package edu.hitsz.aircraft;

import edu.hitsz.basic.AbstractFlyingObject;
import edu.hitsz.bullet.BaseBullet;
import edu.hitsz.strategy.NoShootStrategy;
import edu.hitsz.strategy.ShootStrategy;

import java.util.List;

/**
 * 所有种类飞机的抽象父类；同时作为策略模式上下文，将开火行为委托给 ShootStrategy。
 */
public abstract class AbstractAircraft extends AbstractFlyingObject {

    protected int maxHp;
    protected int hp;
    protected int shootNum = 1;
    protected int power = 0;
    // 屏幕坐标的 Y 轴向下，敌机默认向下射击。
    protected int direction = 1;
    protected ShootStrategy shootStrategy = new NoShootStrategy();

    public AbstractAircraft(int locationX, int locationY, int speedX, int speedY, int hp) {
        super(locationX, locationY, speedX, speedY);
        this.hp = hp;
        this.maxHp = hp;
    }

    public void decreaseHp(int decrease) {
        hp = hp - decrease;
        if (hp <= 0) {
            vanish();
            hp = 0;
        }
    }

    public void increaseHp(int amount) {
        if (amount <= 0) {
            return;
        }
        // 回血不能超过初始生命上限 maxHp。
        hp = hp + amount;
        if (hp > maxHp) {
            hp = maxHp;
        }
    }

    public int getHp() {
        return hp;
    }

    public int getShootNum() {
        return shootNum;
    }

    public void setShootNum(int shootNum) {
        if (shootNum > 0) {
            this.shootNum = shootNum;
        }
    }

    public int getPower() {
        return power;
    }

    public void setPower(int power) {
        if (power >= 0) {
            this.power = power;
        }
    }

    public int getDirection() {
        return direction;
    }

    public void setDirection(int direction) {
        this.direction = direction;
    }

    public int getSpeedX() {
        return speedX;
    }

    public ShootStrategy getShootStrategy() {
        return shootStrategy;
    }

    public void setShootStrategy(ShootStrategy shootStrategy) {
        if (shootStrategy != null) {
            this.shootStrategy = shootStrategy;
        }
    }

    public List<BaseBullet> shoot() {
        // 飞机提供射击参数，当前策略负责决定弹道和生成子弹。
        return shootStrategy.shoot(this);
    }
}
