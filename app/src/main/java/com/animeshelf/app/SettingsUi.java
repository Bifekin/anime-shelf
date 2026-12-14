package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Plain preference rows and shared task-page primitives. */
public final class SettingsUi {
    public static boolean isDarkTheme(Context c){
        return (c.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
    }
    public static int doneColor(Context c){return isDarkTheme(c)?0xFF6EE7B7:0xFF15803D;}
    public static int skippedColor(Context c){return isDarkTheme(c)?0xFFFBBF24:0xFFB45309;}
    public static int dangerColor(Context c){return isDarkTheme(c)?0xFFF87171:0xFFDC2626;}
    public static int runningColor(Context c){return isDarkTheme(c)?0xFF60A5FA:0xFF1D4ED8;}

    public static void chrome(Activity a,View root){Ui.blueChrome(a,a.getWindow(),root,R.color.settings_background);}
    public static LinearLayout toolbar(Activity a,String title){LinearLayout bar=Ui.toolbar(a,title,null,null);bar.removeViewAt(0);ImageButton back=ToolbarIcons.button(a,"back","返回",a::finish);back.setImageDrawable(new ToolbarIcons.Icon("back",Color.WHITE));bar.addView(back,0,new LinearLayout.LayoutParams(Ui.dp(a,48),-1));return bar;}

    public static void taskHistoryMenu(Activity a,LinearLayout bar,Runnable clear){
        taskMenu(a,bar,clear,null);
    }

    public static ImageButton taskMenu(Activity a,LinearLayout bar,Runnable clearCompleted,Runnable showHelp){
        ImageButton more=ToolbarIcons.button(a,"more","更多选项",()->{});
        more.setImageDrawable(new ToolbarIcons.Icon("more",Color.WHITE));
        more.setOnClickListener(v->{
            PopupMenu menu=new PopupMenu(a,more);
            menu.getMenu().add(0,1,0,"删除所有完成任务记录").setOnMenuItemClickListener(item->{
                new AlertDialog.Builder(a).setTitle("删除所有完成任务记录？")
                        .setMessage("此操作会清空本页已完成的任务记录。未完成任务、媒体和处理结果会保留。")
                        .setNegativeButton("取消",null).setPositiveButton("删除",(dialog,which)->clearCompleted.run()).show();
                return true;
            });
            if(showHelp!=null){
                menu.getMenu().add(0,2,1,"说明").setOnMenuItemClickListener(item->{showHelp.run();return true;});
            }
            menu.show();
        });
        bar.addView(more);
        return more;
    }

    public static void showHelp(Activity a,String title,String message){
        new AlertDialog.Builder(a).setTitle(title).setMessage(message).setPositiveButton("知道了",null).show();
    }

    public static TextView section(Context c,String text){TextView title=Ui.muted(c,text);title.setTextSize(13);title.setTextColor(GalleryPalette.action(c));title.setPadding(Ui.dp(c,16),Ui.dp(c,14),Ui.dp(c,16),Ui.dp(c,6));return title;}

    public static LinearLayout row(Context c,String title,String hint,Runnable action){
        LinearLayout row=new LinearLayout(c);row.setOrientation(LinearLayout.VERTICAL);row.setGravity(Gravity.CENTER_VERTICAL);row.setMinimumHeight(Ui.dp(c,52));row.setPadding(Ui.dp(c,16),Ui.dp(c,10),Ui.dp(c,16),Ui.dp(c,10));
        TextView name=Ui.title(c,title,16);name.setTypeface(name.getTypeface(),Typeface.NORMAL);name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(name);
        if(hint!=null&&!hint.isEmpty()){TextView detail=Ui.muted(c,hint);detail.setTextSize(13);detail.setTextColor(c.getColor(R.color.settings_secondary));detail.setPadding(0,Ui.dp(c,2),0,0);detail.setLineSpacing(Ui.dp(c,2),1);detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(detail);}
        android.util.TypedValue ripple=new android.util.TypedValue();c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);row.setBackgroundResource(ripple.resourceId);row.setFocusable(true);row.setContentDescription(title+(hint==null||hint.isEmpty()?"":"，"+hint));row.setOnClickListener(v->action.run());return row;
    }

    public static LinearLayout compactRow(Context c,String title,String subtitle,int subtitleColor,boolean boldSubtitle,Runnable action){
        LinearLayout row=new LinearLayout(c);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c,44));
        row.setPadding(Ui.dp(c,16),Ui.dp(c,6),Ui.dp(c,16),Ui.dp(c,6));

        TextView name=Ui.title(c,title,15);
        name.setTypeface(name.getTypeface(),Typeface.NORMAL);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(name);

        if(subtitle!=null&&!subtitle.isEmpty()){
            TextView detail=Ui.muted(c,subtitle);
            detail.setTextSize(13);
            detail.setTextColor(subtitleColor!=0?subtitleColor:c.getColor(R.color.settings_secondary));
            detail.setTypeface(detail.getTypeface(),boldSubtitle?Typeface.BOLD:Typeface.NORMAL);
            detail.setPadding(0,Ui.dp(c,2),0,0);
            detail.setSingleLine(true);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(detail);
        }

        android.util.TypedValue ripple=new android.util.TypedValue();
        c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true);
        row.setBackgroundResource(ripple.resourceId);
        row.setContentDescription(title+(subtitle==null||subtitle.isEmpty()?"":"，"+subtitle));
        if(action!=null){
            row.setFocusable(true);
            row.setOnClickListener(v->action.run());
        }else{
            row.setClickable(false);
            row.setFocusable(false);
        }
        return row;
    }

    public static TextView capsuleChip(Context c,String label,boolean active,int accentColor,boolean emphasize,Runnable action){
        TextView chip=new TextView(c);
        chip.setText(label);
        chip.setTextSize(13);
        chip.setSingleLine(true);
        chip.setTypeface(null,active||emphasize?Typeface.BOLD:Typeface.NORMAL);
        int accent=accentColor!=0?accentColor:GalleryPalette.action(c);
        int textColor=active
                ?(emphasize?GalleryPalette.foreground(accent):accent)
                :(emphasize?accent:c.getColor(R.color.text));
        chip.setTextColor(textColor);
        chip.setPadding(Ui.dp(c,12),Ui.dp(c,6),Ui.dp(c,12),Ui.dp(c,6));

        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(Ui.dp(c,16));
        if(active){
            bg.setColor(emphasize?accent:c.getColor(R.color.surface2));
            bg.setStroke(Ui.dp(c,1),accent);
        }else{
            bg.setColor(c.getColor(R.color.surface));
            bg.setStroke(Ui.dp(c,1),emphasize?accent:c.getColor(R.color.line));
        }
        chip.setBackground(bg);
        chip.setClickable(true);
        chip.setFocusable(true);
        if(action!=null)chip.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.rightMargin=Ui.dp(c,8);
        chip.setLayoutParams(lp);
        return chip;
    }

    public static TextView actionPill(Context c,String label,int accentColor,boolean filled,Runnable action){
        TextView pill=new TextView(c);
        pill.setText(label);
        pill.setTextSize(13);
        pill.setSingleLine(true);
        pill.setTypeface(null,Typeface.BOLD);
        int accent=accentColor!=0?accentColor:GalleryPalette.action(c);
        pill.setTextColor(filled?GalleryPalette.foreground(accent):accent);
        pill.setPadding(Ui.dp(c,14),Ui.dp(c,7),Ui.dp(c,14),Ui.dp(c,7));

        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(Ui.dp(c,16));
        bg.setColor(filled?accent:c.getColor(R.color.surface));
        bg.setStroke(Ui.dp(c,1),accent);
        pill.setBackground(bg);
        pill.setClickable(true);
        pill.setFocusable(true);
        if(action!=null)pill.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.rightMargin=Ui.dp(c,8);
        pill.setLayoutParams(lp);
        return pill;
    }

    public static View spacer(Context c){
        View v=new View(c);
        v.setTag("bottom_pin_spacer");
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
        return v;
    }

    public static void divider(LinearLayout parent){Context c=parent.getContext();View line=new View(c);line.setBackgroundColor(c.getColor(R.color.line));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(c,1));parent.addView(line,lp);}
    public static TextView note(Context c,String text){TextView note=Ui.muted(c,text);note.setTextSize(13);note.setTextColor(c.getColor(R.color.settings_secondary));note.setLineSpacing(Ui.dp(c,3),1);note.setPadding(Ui.dp(c,20),Ui.dp(c,14),Ui.dp(c,20),Ui.dp(c,14));return note;}
}
