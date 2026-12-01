package edu.hitsz.observer;

/** 观察者模式具体主题：广播冰冻事件，具体冻结或减速行为由各观察者实现。 */
public class FreezePropSubject extends PropSubject {

    @Override
    public int notifyObservers() {
        // 冻结由各目标处理，道具本身只通知并清空本次名单。
        for (PropObserver observer : observers) {
            observer.onFreeze();
        }
        observers.clear();
        System.out.println("冰冻道具触发");
        return 0;
    }
}
