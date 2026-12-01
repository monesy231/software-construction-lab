package edu.hitsz.supply;

import edu.hitsz.aircraft.HeroAircraft;
import edu.hitsz.application.Main;
import edu.hitsz.basic.AbstractFlyingObject;

/**
 * 所有道具的抽象父类
 */
public abstract class AbstractSupply extends AbstractFlyingObject {

    public AbstractSupply(int locationX, int locationY, int speedX, int speedY) {
        super(locationX, locationY, speedX, speedY);
    }

    @Override
    public void forward() {
        super.forward();
        // 掉出画面底边后标为失效，由游戏循环统一清理。
        if (locationY >= Main.WINDOW_HEIGHT) {
            vanish();
        }
    }

    /** 英雄机拾取道具时，由具体道具执行对应效果。 */
    public abstract void activate(HeroAircraft heroAircraft);
}
