package edu.hitsz;

import android.content.Context;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import edu.hitsz.score.ScoreRecord;

/** 本地榜和云端榜共用一个 ListView 适配器，按查询结果的顺序显示成绩。 */
final class RankAdapter extends BaseAdapter {
    private final LayoutInflater inflater;
    private final Consumer<ScoreRecord> deleteAction;
    private final java.text.DateFormat dateFormat;
    private final java.text.DateFormat timeFormat;
    private final NumberFormat numberFormat;
    private List<ScoreRecord> records = List.of();
    private boolean deleteVisible = true;

    RankAdapter(Context context, Consumer<ScoreRecord> deleteAction) {
        inflater = LayoutInflater.from(context);
        this.deleteAction = deleteAction;
        // 日期和时间沿用手机的显示格式，名次和分数不加千位分隔符。
        dateFormat = DateFormat.getDateFormat(context);
        timeFormat = DateFormat.getTimeFormat(context);
        numberFormat = NumberFormat.getIntegerInstance();
        numberFormat.setGroupingUsed(false);
    }

    void setDeleteVisible(boolean visible) {
        if (this.deleteVisible != visible) {
            this.deleteVisible = visible;
            notifyDataSetChanged();
        }
    }

    void replace(List<ScoreRecord> records) {
        this.records = records;
        // 数据源更新后通知列表重新绑定可见行。
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return records.size();
    }

    @Override
    public ScoreRecord getItem(int position) {
        return records.get(position);
    }

    @Override
    public long getItemId(int position) {
        // 列表排序会变，记录 ID 始终对应同一条成绩。
        return getItem(position).id();
    }

    @Override
    public boolean hasStableIds() {
        return true;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        // 首次加载 item_rank 时缓存子控件，滚动复用行时可直接取出。
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_rank, parent, false);
            convertView.setTag(new ViewHolder(convertView));
        }
        ViewHolder row = (ViewHolder) convertView.getTag();
        Context context = parent.getContext();
        ScoreRecord record = getItem(position);
        int rank = position + 1;
        Date playedAt = new Date(record.playedAt());
        row.place.setText(numberFormat.format(rank));
        row.name.setText(record.playerName());
        row.points.setText(numberFormat.format(record.score()));
        row.time.setText(context.getString(R.string.ranking_date_time,
                dateFormat.format(playedAt), timeFormat.format(playedAt)));
        // 复用第一名的行时要重设配色，避免其他名次保留高亮。
        convertView.setBackgroundColor(context.getColor(
                position == 0 ? R.color.rank_top_background : R.color.rank_background));
        row.place.setTextColor(context.getColor(
                position == 0 ? R.color.rank_top_text : R.color.rank_text));
        // 复用行时重新绑定当前记录。云端榜隐藏删除按钮并清除旧监听。
        row.delete.setVisibility(deleteVisible ? View.VISIBLE : View.GONE);
        if (deleteVisible) {
            row.delete.setContentDescription(context.getString(
                    R.string.ranking_delete_label, rank, record.playerName()));
            row.delete.setOnClickListener(view -> deleteAction.accept(record));
        } else {
            row.delete.setOnClickListener(null);
        }
        return convertView;
    }

    private static final class ViewHolder {
        final TextView place;
        final TextView name;
        final TextView points;
        final TextView time;
        final Button delete;

        ViewHolder(View view) {
            place = view.findViewById(R.id.rank_place);
            name = view.findViewById(R.id.rank_name);
            points = view.findViewById(R.id.rank_points);
            time = view.findViewById(R.id.rank_time);
            delete = view.findViewById(R.id.rank_delete);
        }
    }
}
