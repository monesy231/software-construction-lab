package edu.hitsz.strategy;

import edu.hitsz.aircraft.AbstractAircraft;
import edu.hitsz.aircraft.HeroAircraft;
import edu.hitsz.bullet.BaseBullet;
import edu.hitsz.bullet.EnemyBullet;
import edu.hitsz.bullet.HeroBullet;

import java.util.List;

/** 策略模式抽象策略：定义飞机开火接口，具体子类决定子弹数量与弹道分布。 */
public interface ShootStrategy {


    List<BaseBullet> shoot(AbstractAircraft aircraft);
    // 统一按发射方创建子弹，子弹伤害取自飞机当前火力。
    default BaseBullet createBullet(AbstractAircraft aircraft, int x, int y, int speedX, int speedY) {
        if (aircraft instanceof HeroAircraft) {
            return new HeroBullet(x, y, speedX, speedY, aircraft.getPower());
        }
        return new EnemyBullet(x, y, speedX, speedY, aircraft.getPower());
    }
}
