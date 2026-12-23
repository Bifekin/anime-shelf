package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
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
                new GalleryDialogBuilder(a,true).setTitle("删除所有完成任务记录？")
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
        new GalleryDialogBuilder(a).setTitle(title).setMessage(message).setPositiveButton("知道了",null).show();
    }

    public static TextView section(Context c,String text){
        TextView title=Ui.muted(c,text);
        title.setAccessibilityHeading(true);
        title.setTextSize(13);
        title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        title.setTextColor(GalleryPalette.readable(GalleryPalette.action(c),GalleryTone.of(c).settings,Ui.isLight(c)));
        title.setPaddingRelative(Ui.dp(c,16),Ui.dp(c,12),Ui.dp(c,16),Ui.dp(c,4));
        Ui.themeText(title,GalleryTone.of(c).settings);
        return title;
    }

    public static LinearLayout row(Context c,String title,String hint,Runnable action){
        return row(c,title,hint,action,null);
    }

    static LinearLayout row(Context c,String title,String hint,Runnable action,
                            java.util.function.Consumer<TextView> onDetail){
        return textRow(c,title,hint,0,false,false,action,onDetail);
    }

    public static LinearLayout compactRow(Context c,String title,String subtitle,int subtitleColor,boolean boldSubtitle,Runnable action){
        return textRow(c,title,subtitle,subtitleColor,boldSubtitle,true,action,null);
    }

    // Retain the existing hierarchy for shared rows. Live summaries can bind explicitly.
    private static LinearLayout textRow(Context c,String title,String subtitle,int subtitleColor,
                                        boolean boldSubtitle,boolean compact,Runnable action,
                                        java.util.function.Consumer<TextView> onDetail){
        LinearLayout row=new LinearLayout(c);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c,48));
        int inset=Ui.dp(c,compact?6:8);
        row.setPaddingRelative(Ui.dp(c,16),inset,Ui.dp(c,16),inset);

        TextView name=Ui.title(c,title,15);
        name.setTypeface(Typeface.DEFAULT);
        name.setIncludeFontPadding(false);
        name.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        Ui.themeText(name,GalleryTone.of(c).settings);
        row.addView(name);
        if(!TextUtils.isEmpty(subtitle)||onDetail!=null){
            TextView detail=Ui.muted(c,subtitle);
            detail.setTextSize(13);
            int color=subtitleColor!=0?subtitleColor:c.getColor(R.color.settings_secondary);
            detail.setTextColor(secondary(c,color));
            if(boldSubtitle)detail.setTypeface(Typeface.DEFAULT_BOLD);
            detail.setIncludeFontPadding(false);
            detail.setPadding(0,Ui.dp(c,2),0,0);
            detail.setLineSpacing(Ui.dp(c,2),1);
            detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            Ui.themeText(detail,GalleryTone.of(c).settings);
            row.addView(detail);
            if(onDetail!=null)onDetail.accept(detail);
        }
        if(compact)for(int i=0;i<row.getChildCount();i++){
            TextView line=(TextView)row.getChildAt(i);
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.END);
        }
        row.setContentDescription(title+(TextUtils.isEmpty(subtitle)?"":"，"+subtitle));
        if(action!=null){
            int accent=GalleryPalette.action(c);
            row.setBackground(ActionStyle.feedback(Ui.roundRect(Color.TRANSPARENT,0),Color.TRANSPARENT,accent,0));
            row.setFocusable(true);
            row.setPointerIcon(PointerIcon.getSystemIcon(c,PointerIcon.TYPE_HAND));
            row.setOnClickListener(v->action.run());
        }
        return row;
    }

    public static TextView capsuleChip(Context c,String label,boolean active,int accentColor,boolean emphasize,Runnable action){
        TextView chip=new TextView(c);
        chip.setText(label);
        chip.setSingleLine(true);
        int accent=accentColor!=0?accentColor:GalleryPalette.of(c).fill;
        ActionStyle.tinted(chip,accent,active,emphasize);
        chip.setSelected(active);
        chip.setClickable(true);
        chip.setFocusable(true);
        if(action!=null)chip.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
        lp.rightMargin=Ui.dp(c,8);
        chip.setLayoutParams(lp);
        return chip;
    }

    public static TextView actionPill(Context c,String label,int accentColor,boolean emphasize,Runnable action){
        TextView pill=new TextView(c);
        pill.setText(label);
        ActionStyle.secondary(pill);
        if(accentColor!=0)pill.setTextColor(accentColor);
        if(!emphasize)pill.setTypeface(Typeface.DEFAULT);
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

    public static void divider(LinearLayout parent){Context c=parent.getContext();View line=new View(c);line.setBackgroundColor(GalleryTone.of(c).edge);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(c,1));parent.addView(line,lp);}
    private static int secondary(Context c,int color){
        int surface=GalleryTone.of(c).settings;
        return surface==GalleryTone.FSTOP_BLUE?GalleryPalette.readable(color,surface,false):color;
    }
    public static TextView note(Context c,String text){TextView note=Ui.muted(c,text);note.setTextSize(13);note.setTextColor(secondary(c,c.getColor(R.color.settings_secondary)));note.setLineSpacing(Ui.dp(c,3),1);note.setPadding(Ui.dp(c,20),Ui.dp(c,14),Ui.dp(c,20),Ui.dp(c,14));Ui.themeText(note,GalleryTone.of(c).settings);return note;}
}
