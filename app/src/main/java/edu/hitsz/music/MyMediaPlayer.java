package edu.hitsz.music;

import android.content.Context;
import android.media.MediaPlayer;

import edu.hitsz.R;

/**
 * 封装循环背景音乐播放（普通 BGM 与 Boss BGM），由 MusicManager 在主线程调用。
 */
public class MyMediaPlayer {
    private final Context appContext;
    private MediaPlayer bgmPlayer;
    private MediaPlayer bossBgmPlayer;
    private boolean paused;
    private boolean released;

    public MyMediaPlayer(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void playBgm() {
        if (released) {
            return;
        }
        // 第一次请求时才创建普通配乐，后续复用播放器。
        if (bgmPlayer == null) {
            bgmPlayer = createLoopingPlayer(R.raw.bgm);
        }
        syncPlaybackState();
    }

    /** Boss 出场时保留普通配乐的播放器，退场后可从原位置续播。 */
    public void playBossBgm() {
        if (released) {
            return;
        }
        if (bossBgmPlayer == null) {
            bossBgmPlayer = createLoopingPlayer(R.raw.bgm_boss);
        }
        syncPlaybackState();
    }

    public void stopBgm() {
        if (bgmPlayer != null) {
            bgmPlayer.release();
            bgmPlayer = null;
        }
        syncPlaybackState();
    }

    public void stopBossBgm() {
        if (bossBgmPlayer != null) {
            bossBgmPlayer.release();
            bossBgmPlayer = null;
        }
        syncPlaybackState();
    }

    public void stopAll() {
        // 本局结束时释放两首配乐，页面暂停时则只暂停播放。
        if (bgmPlayer != null) {
            bgmPlayer.release();
            bgmPlayer = null;
        }
        if (bossBgmPlayer != null) {
            bossBgmPlayer.release();
            bossBgmPlayer = null;
        }
    }

    public void pause() {
        paused = true;
        syncPlaybackState();
    }

    public void resume() {
        paused = false;
        syncPlaybackState();
    }

    public void release() {
        released = true;
        stopAll();
    }

    /** 从 res/raw 创建播放器，用 MediaPlayer 自带的循环模式重复播放。 */
    private MediaPlayer createLoopingPlayer(int resourceId) {
        MediaPlayer player = MediaPlayer.create(appContext, resourceId);
        if (player != null) {
            player.setLooping(true);
        }
        return player;
    }

    private void syncPlaybackState() {
        if (released) {
            return;
        }
        // 回到前台时有 Boss 就只播 Boss 配乐，避免两首曲子同时响起。
        boolean playBoss = !paused && bossBgmPlayer != null;
        boolean playNormal = !paused && bossBgmPlayer == null && bgmPlayer != null;
        setPlaying(bgmPlayer, playNormal);
        setPlaying(bossBgmPlayer, playBoss);
    }

    private void setPlaying(MediaPlayer player, boolean play) {
        if (player == null) {
            return;
        }
        // 只有当前状态与目标状态不一致时才切换。
        if (play && !player.isPlaying()) {
            player.start();
        } else if (!play && player.isPlaying()) {
            player.pause();
        }
    }
}
