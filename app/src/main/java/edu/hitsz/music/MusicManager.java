package edu.hitsz.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * GameActivity 管理音频资源的生命周期，Game 只负责触发播放事件。
 * 长配乐交给 MediaPlayer 循环播放，短音效交给 SoundPool 叠加播放。
 */
public class MusicManager {

    public static final String BGM = "bgm";
    public static final String BOSS_BGM = "boss_bgm";

    public static final String BGM_PATH = "bgm";
    public static final String BOSS_BGM_PATH = "bgm_boss";
    public static final String BOMB_EXPLOSION_PATH = "bomb_explosion";
    public static final String BULLET_HIT_PATH = "bullet_hit";
    public static final String GAME_OVER_PATH = "game_over";
    public static final String GET_SUPPLY_PATH = "get_supply";

    private final boolean enabled;
    // 游戏线程和页面都可提交音频操作，由主线程按顺序执行。
    private final Handler audioHandler = new Handler(Looper.getMainLooper());
    private MyMediaPlayer mediaPlayer;
    private MySoundPool soundPool;
    private boolean paused;
    private boolean released;

    public MusicManager(Context context, boolean enabled) {
        this.enabled = enabled;
        // 静音模式跳过播放器和音效池的创建。
        if (enabled) {
            Context appContext = context.getApplicationContext();
            this.mediaPlayer = new MyMediaPlayer(appContext);
            this.soundPool = new MySoundPool(appContext);
        }
    }

    /** 保留原游戏的曲目标识，由播放器选择对应的 Android 音频资源。 */
    public void loop(String key, String path) {
        audioHandler.post(() -> {
            if (!enabled || released || mediaPlayer == null) {
                return;
            }
            if (BOSS_BGM.equals(key) || BOSS_BGM_PATH.equals(path)) {
                mediaPlayer.playBossBgm();
            } else if (BGM.equals(key) || BGM_PATH.equals(path)) {
                mediaPlayer.playBgm();
            }
        });
    }

    public void playOnce(String path) {
        audioHandler.post(() -> {
            // 暂停期间忽略新触发的音效请求。
            if (!enabled || released || paused || soundPool == null) {
                return;
            }
            soundPool.play(path);
        });
    }

    public void stop(String key) {
        audioHandler.post(() -> {
            if (!enabled || released || mediaPlayer == null) {
                return;
            }
            if (BOSS_BGM.equals(key)) {
                mediaPlayer.stopBossBgm();
            } else if (BGM.equals(key)) {
                mediaPlayer.stopBgm();
            }
        });
    }

    /** 结算时只停配乐，让游戏结束音效继续播放。 */
    public void stopAllLoopMusic() {
        audioHandler.post(() -> {
            if (!enabled || released || mediaPlayer == null) {
                return;
            }
            mediaPlayer.stopAll();
        });
    }

    /** 页面暂停时一并暂停两个播放器，保留当前播放进度。 */
    public void pause() {
        audioHandler.post(() -> {
            if (!enabled || released) {
                return;
            }
            paused = true;
            if (mediaPlayer != null) {
                mediaPlayer.pause();
            }
            if (soundPool != null) {
                soundPool.pause();
            }
        });
    }

    public void resume() {
        audioHandler.post(() -> {
            if (!enabled || released) {
                return;
            }
            paused = false;
            if (mediaPlayer != null) {
                mediaPlayer.resume();
            }
            if (soundPool != null) {
                soundPool.resume();
            }
        });
    }

    /** 由游戏 Activity 在主线程销毁时调用。 */
    public void release() {
        released = true;
        // 清空已排队的操作，再释放两个音频组件。
        audioHandler.removeCallbacksAndMessages(null);
        if (mediaPlayer != null) {
            mediaPlayer.release();
            mediaPlayer = null;
        }
        if (soundPool != null) {
            soundPool.release();
            soundPool = null;
        }
    }
}
