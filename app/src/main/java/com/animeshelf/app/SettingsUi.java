package com.animeshelf.app;

import android.content.Context;
import android.graphics.Typeface;
import android.view.*;
import android.widget.*;

/** Plain preference rows shared by settings and metadata status. */
public final class SettingsUi {
    public static void chrome(android.app.Activity a,View root){Ui.blueChrome(a,a.getWindow(),root,R.color.settings_background);}
    public static LinearLayout toolbar(android.app.Activity a,String title){LinearLayout bar=Ui.toolbar(a,title,null,null);bar.removeViewAt(0);ImageButton back=ToolbarIcons.button(a,"back","返回",a::finish);back.setImageDrawable(new ToolbarIcons.Icon("back",android.graphics.Color.WHITE));bar.addView(back,0,new LinearLayout.LayoutParams(Ui.dp(a,48),-1));return bar;}
    public static void taskHistoryMenu(android.app.Activity a,LinearLayout bar,Runnable clear){
        ImageButton more=ToolbarIcons.button(a,"more","更多选项",()->{});
        more.setImageDrawable(new ToolbarIcons.Icon("more",android.graphics.Color.WHITE));
        more.setOnClickListener(v->{
            PopupMenu menu=new PopupMenu(a,more);
            menu.getMenu().add("删除所有完成任务记录").setOnMenuItemClickListener(item->{
                new android.app.AlertDialog.Builder(a).setTitle("删除所有完成任务记录？")
                        .setMessage("此操作会清空本页已完成的任务记录。未完成任务、媒体和处理结果会保留。")
                        .setNegativeButton("取消",null).setPositiveButton("删除",(dialog,which)->clear.run()).show();
                return true;
            });
            menu.show();
        });
        bar.addView(more);
    }
    public static TextView section(Context c,String text){TextView title=Ui.muted(c,text);title.setTextSize(13);title.setTextColor(c.getColor(R.color.dialog_action));title.setPadding(Ui.dp(c,16),Ui.dp(c,16),Ui.dp(c,16),Ui.dp(c,6));return title;}
    public static LinearLayout row(Context c,String title,String hint,Runnable action){
        LinearLayout row=new LinearLayout(c);row.setOrientation(LinearLayout.VERTICAL);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(Ui.dp(c,52));row.setPadding(Ui.dp(c,16),Ui.dp(c,10),Ui.dp(c,16),Ui.dp(c,10));
        TextView name=Ui.title(c,title,16);name.setTypeface(name.getTypeface(),Typeface.NORMAL);name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(name);
        if(hint!=null&&!hint.isEmpty()){TextView detail=Ui.muted(c,hint);detail.setTextSize(13);detail.setTextColor(c.getColor(R.color.settings_secondary));detail.setPadding(0,Ui.dp(c,2),0,0);detail.setLineSpacing(Ui.dp(c,2),1);detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(detail);}
        android.util.TypedValue ripple=new android.util.TypedValue();c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);row.setBackgroundResource(ripple.resourceId);row.setFocusable(true);row.setContentDescription(title+(hint==null||hint.isEmpty()?"":"，"+hint));row.setOnClickListener(v->action.run());return row;
    }
    public static void divider(LinearLayout parent){Context c=parent.getContext();View line=new View(c);line.setBackgroundColor(c.getColor(R.color.line));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(c,1));parent.addView(line,lp);}
    public static TextView note(Context c,String text){TextView note=Ui.muted(c,text);note.setTextSize(13);note.setTextColor(c.getColor(R.color.settings_secondary));note.setLineSpacing(Ui.dp(c,3),1);note.setPadding(Ui.dp(c,20),Ui.dp(c,16),Ui.dp(c,20),Ui.dp(c,16));return note;}
}
