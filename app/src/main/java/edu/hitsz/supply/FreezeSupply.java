package edu.hitsz.supply;

import edu.hitsz.aircraft.HeroAircraft;

/**
 * 冰冻道具。Game 收集画面中的目标，并通过观察者模式触发冰冻。
 */
public class FreezeSupply extends AbstractSupply {

    public FreezeSupply(int locationX, int locationY, int speedX, int speedY) {
        super(locationX, locationY, speedX, speedY);
    }

    @Override
    public void activate(HeroAircraft heroAircraft) {
        System.out.println("FreezeSupply active!");
    }
}
