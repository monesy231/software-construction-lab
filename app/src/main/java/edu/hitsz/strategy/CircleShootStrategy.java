package edu.hitsz.strategy;

import edu.hitsz.aircraft.AbstractAircraft;
import edu.hitsz.aircraft.HeroAircraft;
import edu.hitsz.bullet.BaseBullet;

import java.util.LinkedList;
import java.util.List;

/** 具体策略：全向环形弹道，按等分圆周角将弹速分解为正交分量。 */
public class CircleShootStrategy implements ShootStrategy {

    @Override
    public List<BaseBullet> shoot(AbstractAircraft aircraft) {
        List<BaseBullet> bullets = new LinkedList<>();
        int shootNum = Math.max(1, aircraft.getShootNum());
        int bulletSpeed = aircraft instanceof HeroAircraft ? 8 : 6;

        // 在一整圈中均匀取角度，分解成横向和纵向速度。
        for (int i = 0; i < shootNum; i++) {
            double angle = 2 * Math.PI * i / shootNum;
            int speedX = (int) Math.round(bulletSpeed * Math.cos(angle));
            int speedY = (int) Math.round(bulletSpeed * Math.sin(angle));
            bullets.add(createBullet(
                    aircraft,
                    aircraft.getLocationX(),
                    aircraft.getLocationY(),
                    speedX,
                    speedY
            ));
        }
        return bullets;
    }
}
