package edu.hitsz.application;

import android.annotation.SuppressLint;
import android.content.Context;

import java.util.function.IntConsumer;

import edu.hitsz.music.MusicManager;

/**
 * 模板模式具体类：简单模式。
 * 不生成 Boss，难度不随时间变化。
 * 由 GameActivity 创建并传入音频管理器和结算回调，无需 XML 构造方法。
 */
@SuppressLint("ViewConstructor")
public class EasyGame extends Game {

    public EasyGame(Context context, MusicManager musicManager, IntConsumer onGameOver) {
        super(context, GameDifficulty.EASY, musicManager, onGameOver);
    }

    @Override
    protected void initDifficultyConfig() {
        enemyMaxNumber = 5;
        enemySpawnCycle = 32;
        heroShootCycle = 20;
        enemyShootCycle = 26;
        // 设为整数上限以禁用 Boss 生成触发条件。
        bossScoreThreshold = Integer.MAX_VALUE;
        nextBossScoreThreshold = bossScoreThreshold;

        mobProbability = 0.50;
        eliteProbability = 0.78;
        elitePlusProbability = 0.93;

        System.out.println("简单模式初始化：不生成 Boss，难度不随时间递增。");
    }

    @Override
    protected void increaseDifficultyIfNeeded() {
        // 简单模式不递增难度
    }

    @Override
    protected boolean canCreateBoss() {
        return false;
    }

    @Override
    protected void afterBossCreated() {
        // 简单模式不会进入此逻辑
    }
}
