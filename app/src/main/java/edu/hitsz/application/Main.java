package edu.hitsz.application;

/** 保留原有边界字段，Android 的启动入口已移到 MainActivity。 */
public class Main {
    // 初始尺寸只作占位，Game.surfaceChanged() 会写入实际画布宽高。
    public static int WINDOW_WIDTH = 512;
    public static int WINDOW_HEIGHT = 768;
}
