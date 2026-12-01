package edu.hitsz.strategy;

import edu.hitsz.aircraft.AbstractAircraft;
import edu.hitsz.bullet.BaseBullet;

import java.util.LinkedList;
import java.util.List;

/** 具体策略：扇形散射，在对称位置基础上附加正负横向分速度。 */
public class ScatterShootStrategy implements ShootStrategy {

    @Override
    public List<BaseBullet> shoot(AbstractAircraft aircraft) {
        List<BaseBullet> bullets = new LinkedList<>();
        int shootNum = Math.max(3, aircraft.getShootNum());
        int x = aircraft.getLocationX();
        int y = aircraft.getLocationY() + aircraft.getDirection() * 2;
        int speedY = aircraft.getSpeedY() + aircraft.getDirection() * 6;

        // 子弹从机身两侧对称发出，横向速度让弹道向外展开。
        for (int i = 0; i < shootNum; i++) {
            bullets.add(createBullet(
                    aircraft,
                    x + (i * 2 - shootNum + 1) * 11,
                    y,
                    (i * 2 - shootNum + 1) * 2,
                    speedY
            ));
        }
        return bullets;
    }
}
