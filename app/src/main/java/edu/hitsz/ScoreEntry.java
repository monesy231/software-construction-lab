package edu.hitsz;

import android.app.AlertDialog;
import android.view.View;
import android.widget.EditText;

/** 供 GameActivity 结算弹窗与 ScoreBoardActivity 手动添加弹窗复用的表单输入校验器。 */
final class ScoreEntry {
    final EditText name;
    private final EditText score;

    ScoreEntry(AlertDialog dialog, boolean showScore) {
        name = dialog.findViewById(R.id.score_entry_name);
        score = dialog.findViewById(R.id.score_entry_score);
        // 结算已经有游戏分数，只有手动添加才显示分数输入框。
        score.setVisibility(showScore ? View.VISIBLE : View.GONE);
    }

    String readName() {
        String playerName = name.getText().toString().trim();
        // trim() 不能去掉所有 Unicode 空格，还需拦截只包含全角空格等空白字符的昵称。
        if (playerName.codePoints().allMatch(
                character -> Character.isWhitespace(character) || Character.isSpaceChar(character))) {
            name.requestFocus();
            name.setError(name.getContext().getString(R.string.ranking_name_required));
            return null;
        }
        return playerName;
    }

    Integer readScore() {
        try {
            int points = Integer.parseInt(score.getText().toString());
            if (points >= 0) {
                return points;
            }
        } catch (NumberFormatException ignored) {
            // 空值、格式错误和超出整数范围的分数使用同一个提示。
        }
        score.requestFocus();
        score.setError(score.getContext().getString(R.string.ranking_score_invalid));
        return null;
    }
}
