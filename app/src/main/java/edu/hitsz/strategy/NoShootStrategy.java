package edu.hitsz.strategy;

import edu.hitsz.aircraft.AbstractAircraft;
import edu.hitsz.bullet.BaseBullet;

import java.util.Collections;
import java.util.List;

/** 具体策略：不发射子弹（用于普通敌机及默认状态）。 */
public class NoShootStrategy implements ShootStrategy {

    @Override
    public List<BaseBullet> shoot(AbstractAircraft aircraft) {
        return Collections.emptyList();
    }
}
