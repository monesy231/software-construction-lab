package edu.hitsz.application;

import android.view.MotionEvent;
import android.view.View;

import edu.hitsz.aircraft.HeroAircraft;

/**
 * 用 Android 触摸事件替代鼠标拖动，坐标以游戏视图左上角为原点。
 */
final class HeroController implements View.OnTouchListener {
    private final HeroAircraft heroAircraft;

    HeroController(HeroAircraft heroAircraft) {
        this.heroAircraft = heroAircraft;
    }

    @Override
    public boolean onTouch(View view, MotionEvent motionEvent) {
        int action = motionEvent.getAction();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            // 手指位置对应机身中心，按贴图半宽半高限制坐标。
            int x = (int) motionEvent.getX();
            int y = (int) motionEvent.getY();
            int halfW = heroAircraft.getWidth() / 2;
            int halfH = heroAircraft.getHeight() / 2;
            int clampedX = Math.max(halfW, Math.min(Math.max(halfW, Main.WINDOW_WIDTH - halfW), x));
            int clampedY = Math.max(halfH, Math.min(Math.max(halfH, Main.WINDOW_HEIGHT - halfH), y));
            heroAircraft.setLocation(clampedX, clampedY);
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            // 保留抬手时的标准点击事件，供系统辅助功能识别。
            view.performClick();
            return true;
        }
        return false;
    }
}
