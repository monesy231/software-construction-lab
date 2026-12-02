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
        // Boss 退场后释放专用配乐，并交给状态同步恢复普通配乐。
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
        // 播放状态机：暂停全停；Boss 在场优先播专用曲，退场释放后普通 BGM 从原处续播。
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
