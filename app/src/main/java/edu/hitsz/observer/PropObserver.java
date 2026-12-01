package edu.hitsz.observer;

/** 敌机和敌方子弹实现此接口，分别决定受到炸弹或冰冻时的反应。 */
public interface PropObserver {
    /** 返回本对象被炸弹命中后增加的分数。 */
    int onBomb();

    void onFreeze();
}
