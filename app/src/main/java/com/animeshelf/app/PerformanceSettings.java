package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.*;

final class PerformanceSettings {
    private static final int[] TITLES={R.string.performance_balanced,R.string.performance_browse,R.string.performance_process};
    private static final int[] NOTES={R.string.performance_balanced_note,R.string.performance_browse_note,R.string.performance_process_note};

    static String summary(Context c) {
        return c.getString(TITLES[PerformanceBudget.bind(c).ordinal()]);
    }

    static void show(Activity a,Runnable refresh) {
        var page=new ScrollView(a);
        var group=new RadioGroup(a);
        int pad=Ui.dp(a,16);
        group.setPadding(pad,Ui.dp(a,6),pad,Ui.dp(a,6));
        page.addView(group);
        for (int i=0;i<TITLES.length;i++) {
            RadioButton row=new RadioButton(a);
            row.setId(View.generateViewId());
            ActionStyle.toggle(row);
            row.setSingleLine(false);
            row.setTextSize(15);
            row.setPaddingRelative(Ui.dp(a,6),Ui.dp(a,8),Ui.dp(a,4),Ui.dp(a,8));
            String title=a.getString(TITLES[i]);
            var label=new SpannableString(title+"\n"+a.getString(NOTES[i]));
            label.setSpan(new StyleSpan(Typeface.BOLD),0,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label.setSpan(new RelativeSizeSpan(.86f),title.length()+1,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label.setSpan(new ForegroundColorSpan(a.getColor(R.color.muted)),title.length()+1,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.setText(label);
            group.addView(row,new RadioGroup.LayoutParams(-1,-2));
        }
        group.check(group.getChildAt(PerformanceBudget.bind(a).ordinal()).getId());
        TextView guard=Ui.muted(a,a.getString(R.string.performance_guard));
        guard.setPadding(Ui.dp(a,6),Ui.dp(a,10),Ui.dp(a,6),Ui.dp(a,4));
        group.addView(guard);
        new GalleryDialogBuilder(a).setTitle(R.string.performance_mode).setView(page)
                .setNegativeButton(R.string.performance_cancel,null)
                .setPositiveButton(R.string.performance_apply,(dialog,which) -> {
                    int selected=group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
                    if (selected<0 || selected>=TITLES.length) return;
                    PerformanceBudget.choose(a,PerformanceBudget.Mode.values()[selected]);
                    refresh.run();
                }).show();
    }
    private PerformanceSettings() {}
}
