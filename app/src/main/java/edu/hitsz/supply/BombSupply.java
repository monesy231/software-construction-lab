package edu.hitsz.supply;

import edu.hitsz.aircraft.HeroAircraft;

/**
 * 炸弹道具。Game 收集画面中的目标，并通过观察者模式触发爆炸。
 */
public class BombSupply extends AbstractSupply {

    public BombSupply(int locationX, int locationY, int speedX, int speedY) {
        super(locationX, locationY, speedX, speedY);
    }

    @Override
    public void activate(HeroAircraft heroAircraft) {
        System.out.println("BombSupply active!");
    }
}
