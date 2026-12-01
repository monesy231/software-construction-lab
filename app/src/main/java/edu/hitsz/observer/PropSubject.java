package edu.hitsz.observer;

import java.util.ArrayList;
import java.util.List;

/** 观察者模式抽象主题：维护单次道具事件的目标列表，由子类分发具体通知。 */
public abstract class PropSubject {

    protected final List<PropObserver> observers = new ArrayList<>();

    public void addObserver(PropObserver observer) {
        // 同一个目标只注册一次，避免重复触发效果。
        if (observer != null && !observers.contains(observer)) {
            observers.add(observer);
        }
    }

    public void removeObserver(PropObserver observer) {
        observers.remove(observer);
    }

    public abstract int notifyObservers();
}
