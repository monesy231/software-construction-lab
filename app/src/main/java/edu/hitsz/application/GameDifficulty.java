package edu.hitsz.application;

import edu.hitsz.R;

/** 背景图改用 Android 的 drawable 资源 ID，页面传参和存档使用难度枚举名。 */
public enum GameDifficulty {
    EASY("简单", R.drawable.bg),
    NORMAL("普通", R.drawable.bg2),
    HARD("困难", R.drawable.bg5);

    private final String displayName;
    private final int backgroundResId;

    GameDifficulty(String displayName, int backgroundResId) {
        this.displayName = displayName;
        this.backgroundResId = backgroundResId;
    }

    public String getDisplayName() {
        return displayName;
    }

    int getBackgroundResId() {
        return backgroundResId;
    }

    /** 将页面传递或保存的难度名称还原为枚举，缺失或无效时使用简单模式。 */
    public static GameDifficulty fromName(String name) {
        if (name != null) {
            for (GameDifficulty difficulty : values()) {
                if (difficulty.name().equals(name)) {
                    return difficulty;
                }
            }
        }
        return EASY;
    }
}
