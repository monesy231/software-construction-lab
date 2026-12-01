package edu.hitsz.observer;

/** 观察者模式具体主题：触发炸弹通知并汇总各目标返回的击落得分。 */
public class BombPropSubject extends PropSubject {

    @Override
    public int notifyObservers() {
        // 目标分别处理爆炸效果，再将得分汇总给本局游戏。
        int gainedScore = 0;
        for (PropObserver observer : observers) {
            gainedScore += observer.onBomb();
        }
        // 此次通知结束后释放目标引用。
        observers.clear();
        System.out.println("炸弹道具触发，获得分数：" + gainedScore);
        return gainedScore;
    }
}
