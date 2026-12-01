package edu.hitsz.supply;

import edu.hitsz.aircraft.HeroAircraft;
import edu.hitsz.thread.FirePowerRunnable;

/**
 * 超级火力道具。通过独立任务临时切换为环形弹道，到期后恢复直射。
 */
public class FirePlusSupply extends AbstractSupply {

    private static final long EFFECT_DURATION_MILLIS = 8_000;

    public FirePlusSupply(int locationX, int locationY, int speedX, int speedY) {
        super(locationX, locationY, speedX, speedY);
    }

    @Override
    public void activate(HeroAircraft heroAircraft) {
        new Thread(
                new FirePowerRunnable(heroAircraft, FirePowerRunnable.FirePowerMode.FIRE_PLUS, EFFECT_DURATION_MILLIS),
                "FirePlusSupplyThread"
        ).start();
        System.out.println("FirePlusSupply active!");
    }
}
