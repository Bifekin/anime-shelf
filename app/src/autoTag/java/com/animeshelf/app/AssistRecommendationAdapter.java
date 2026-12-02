package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/** Adapter for AssistActivity grouped recommendations with optional translation and confidence badges. */
final class AssistRecommendationAdapter extends ArrayAdapter<String> {
    private final Activity activity;
    private NavigableMap<Integer, String> groups = new TreeMap<>();
    private Map<Integer, Integer> existingNames = Collections.emptyMap();
    private Map<Integer, String> references = Collections.emptyMap();
    private Map<Integer, String> scores = Collections.emptyMap();

    AssistRecommendationAdapter(Activity activity) {
        super(activity, android.R.layout.simple_list_item_1);
        this.activity = activity;
    }

    TextView createGroupView() {
        TextView view = Ui.title(activity, "", 15);
        view.setMinHeight(Ui.dp(activity, 44));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 6), Ui.dp(activity, 16), Ui.dp(activity, 6));
        view.setBackgroundColor(activity.getColor(R.color.surface2));
        return view;
    }

    void update(NavigableMap<Integer, String> headers, List<String> labels,
                Map<Integer, Integer> existing, Map<Integer, String> translated,
                Map<Integer, String> confidence) {
        groups = headers;
        existingNames = new HashMap<>(existing);
        references = new HashMap<>(translated);
        scores = new HashMap<>(confidence);
        setNotifyOnChange(false);
        clear();
        addAll(labels);
        notifyDataSetChanged();
    }

    @Override public int getViewTypeCount() { return 3; }

    @Override public int getItemViewType(int position) {
        return groups.containsKey(position) ? 2
                : (references.containsKey(position) || scores.containsKey(position) ? 1 : 0);
    }

    @Override public View getView(int position, View view, ViewGroup parent) {
        String header = groups.get(position);
        if (header != null) {
            TextView heading = view instanceof TextView ? (TextView) view : createGroupView();
            heading.setText(header);
            return heading;
        }
        CharSequence label = getItem(position);
        Integer end = existingNames.get(position);
        if (end != null) {
            SpannableString text = new SpannableString(label);
            text.setSpan(new ForegroundColorSpan(activity.getColor(R.color.dialog_action)),
                    0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label = text;
        }
        String reference = references.get(position), confidence = scores.get(position);
        if (reference != null || confidence != null) {
            AnnotatedRow cell = view instanceof AnnotatedRow ? (AnnotatedRow) view : new AnnotatedRow(activity);
            cell.bind(label, reference, confidence);
            return cell;
        }
        TextView cell = (TextView) super.getView(position, view instanceof TextView ? view : null, parent);
        if (cell != view) {
            cell.setTextColor(activity.getColor(R.color.text));
            cell.setSingleLine(false);
            cell.setEllipsize(null);
        }
        cell.setText(label);
        cell.requestLayout();
        return cell;
    }

    private static final class AnnotatedRow extends LinearLayout {
        final TextView title, reference, confidence;
        private final int inset, gap, vertical;

        AnnotatedRow(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            inset = Ui.dp(context, 16);
            gap = Ui.dp(context, 4);
            vertical = Ui.dp(context, 8);
            title = (TextView) LayoutInflater.from(context).inflate(android.R.layout.simple_list_item_1, this, false);
            title.setTextColor(context.getColor(R.color.text));
            title.setSingleLine(false);
            title.setEllipsize(null);
            title.setPaddingRelative(inset, vertical, gap, vertical);
            addView(title, new LinearLayout.LayoutParams(0, -2, 2));
            reference = Ui.muted(context, "");
            reference.setGravity(Gravity.END);
            addView(reference, new LinearLayout.LayoutParams(0, -2, 1));
            confidence = Ui.muted(context, "");
            confidence.setTextSize(11);
            confidence.setSingleLine(true);
            confidence.setTextColor(context.getColor(R.color.recommendation_confidence));
            confidence.setPaddingRelative(gap, vertical, inset, vertical);
            addView(confidence, new LinearLayout.LayoutParams(-2, -2));
        }

        void bind(CharSequence label, String translated, String score) {
            title.setText(label);
            reference.setText(translated);
            reference.setPaddingRelative(gap, vertical, score == null ? inset : gap, vertical);
            reference.setVisibility(translated == null ? View.GONE : View.VISIBLE);
            confidence.setText(score);
            confidence.setContentDescription(score == null ? null : "平均置信度 " + score);
            confidence.setVisibility(score == null ? View.GONE : View.VISIBLE);
            title.forceLayout();
            reference.forceLayout();
            confidence.forceLayout();
            requestLayout();
        }
    }
}
