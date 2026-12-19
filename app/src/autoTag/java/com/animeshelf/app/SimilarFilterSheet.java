package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.function.BiConsumer;

/** The sheet edits a draft. Only Apply changes the grid and its selection. */
public final class SimilarFilterSheet {
    private static final int[] STATES={R.string.group_any,R.string.group_pending,R.string.group_stacked,R.string.group_ignored};
    private static final int[] KINDS={R.string.group_any,R.string.group_new_stack,R.string.group_append_stack};
    private static final int[] KIND_MASKS={0,LibraryQuery.NEW_STACK,LibraryQuery.APPEND_STACK};
    private static final int[] DIRECTORIES={R.string.group_any,R.string.group_cross,R.string.group_same};
    private final SearchStyle ui;
    private final LinearLayout body;
    private final boolean compact;
    private final RadioButton[] states=new RadioButton[4],kinds=new RadioButton[3],directories=new RadioButton[3];
    private final CheckBox named,exact;
    private final TextView hint;

    public static String state(Activity owner,int state){
        return owner.getString(STATES[state]);
    }

    private SimilarFilterSheet(Activity a,int state,int mask){
        ui=new SearchStyle(a);
        var config=a.getResources().getConfiguration();
        compact=config.screenWidthDp>=540&&config.screenHeightDp<=420&&!ui.large;
        body=TagUi.column(a);
        body.setPadding(ui.side,ui.dp(6),ui.side,ui.dp(10));
        radios(R.string.group_status,states,STATES);
        hint=ui.text(ui.str(R.string.group_stack_hint),12,ui.muted,false);
        hint.setPadding(0,ui.dp(6),0,0);
        if(!compact)body.addView(hint);
        radios(R.string.group_action_kind,kinds,KINDS);
        radios(R.string.group_dirs,directories,DIRECTORIES);
        var extra=section(R.string.group_extra);
        named=check(extra,R.string.group_named);
        exact=check(extra,R.string.group_exact);
        if(compact)body.addView(hint);
        var note=ui.text(ui.str(R.string.group_hash),12,ui.muted,false);
        note.setPadding(0,ui.dp(6),0,0);
        body.addView(note);
        set(state,mask);
    }

    private SearchWrap section(int title){
        var label=ui.text(ui.str(title),14,ui.ink,true);
        label.setAccessibilityHeading(true);
        var wrap=new SearchWrap(ui.a,Gravity.START,6);
        if(compact){
            var row=ui.row();
            row.setPadding(0,ui.dp(5),0,ui.dp(5));
            row.addView(label,new LinearLayout.LayoutParams(ui.dp(90),-2));
            row.addView(wrap,new LinearLayout.LayoutParams(0,-2,1));
            body.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }else{
            label.setPadding(0,ui.dp(12),0,ui.dp(6));
            body.addView(label);
            body.addView(wrap,new LinearLayout.LayoutParams(-1,-2));
        }
        return wrap;
    }
    private void radios(int title,RadioButton[] group,int[] labels){
        var wrap=section(title);
        for(int i=0;i<labels.length;i++){
            var b=new RadioButton(ui.a);
            b.setText(labels[i]);
            b.setContentDescription(ui.str(title)+" · "+b.getText());
            b.setOnClickListener(v->choose(group,b));
            group[i]=b;
            wrap.addView(b,new LinearLayout.LayoutParams(-2,-2));
        }
    }
    private void choose(RadioButton[] group,RadioButton value){
        for(var b:group)ActionStyle.similarFilter(b,b==value);
        if(group==states)hint.setVisibility(states[2].isChecked()?View.VISIBLE:View.GONE);
    }
    private CheckBox check(LinearLayout row,int label){
        var b=new CheckBox(ui.a);
        b.setText(label);
        b.setOnClickListener(v->ActionStyle.similarFilter(b,b.isChecked()));
        row.addView(b,new LinearLayout.LayoutParams(-2,-2));
        return b;
    }
    private void set(int state,int mask){
        choose(states,states[state]);
        choose(kinds,kinds[(mask&LibraryQuery.APPEND_STACK)!=0?2:(mask&LibraryQuery.NEW_STACK)!=0?1:0]);
        choose(directories,directories[mask&3]);
        ActionStyle.similarFilter(named,(mask&LibraryQuery.NAMED)!=0);
        ActionStyle.similarFilter(exact,(mask&LibraryQuery.EXACT)!=0);
    }
    private static int checked(RadioButton[] buttons){
        for(int i=0;i<buttons.length;i++)if(buttons[i].isChecked())return i;
        return 0;
    }
    public static AlertDialog show(Activity a,ScrollView scroll,int state,int mask,BiConsumer<Integer,Integer> apply){
        var panel=new SimilarFilterSheet(a,state,mask);
        scroll.addView(panel.body);
        var dialog=new GalleryDialogBuilder(a).setTitle(R.string.group_filter_title)
                .setView(scroll).setNeutralButton(R.string.group_reset,null)
                .setPositiveButton(R.string.group_apply,(d,w)->apply.accept(checked(panel.directories)
                        |KIND_MASKS[checked(panel.kinds)]
                        |(panel.named.isChecked()?LibraryQuery.NAMED:0)
                        |(panel.exact.isChecked()?LibraryQuery.EXACT:0),checked(panel.states))).show();
        dialog.getButton(-3).setOnClickListener(v->panel.set(0,0));
        panel.ui.dialog(dialog);
        dialog.getButton(-3).setTextColor(panel.ui.accent);
        Button confirm=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        panel.ui.surface(confirm,panel.ui.fill,4,0);
        confirm.setTextColor(panel.ui.onFill);
        confirm.setMinimumWidth(panel.ui.dp(56));
        var window=dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(Math.min(panel.ui.dp(560),a.getResources().getDisplayMetrics().widthPixels),-2);
        return dialog;
    }
}
