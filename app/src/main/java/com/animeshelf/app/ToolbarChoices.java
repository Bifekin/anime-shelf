package com.animeshelf.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.function.IntConsumer;

/** Anchored choices with an underline for the active value. */
final class ToolbarChoices {
    private static final int TEXT_SP=16, PADDING_DP=14, ROW_DP=48, ARROW_DP=14;
    private static final int MENU_DP=192, SUBMENU_DP=144;

    static final class Submenu {
        final int row,current;
        final String[] labels;
        final IntConsumer selected;
        Submenu(int row,String[] labels,int current,IntConsumer selected){
            this.row=row;this.labels=labels;this.current=current;this.selected=selected;
        }
    }
    static PopupWindow sort(Activity a,View anchor,String category,String[] keys,String[] labels,
                            boolean defaultAscending,Runnable changed){
        SharedPreferences prefs=a.getSharedPreferences("display",0);
        String fieldKey=category+"Sort",directionKey=category+"Ascending";
        LinearLayout body=TagUi.column(a),fields=TagUi.column(a);
        body.addView(fields);
        PopupWindow popup=panel(a,body,Math.max(Ui.dp(a,MENU_DP),width(a,labels,-1)));
        TextView[] rows=new TextView[labels.length];
        Runnable render=()->{
            String current=prefs.getString(fieldKey,keys[0]);
            if("album".equals(category)&&"modified".equals(current))current="created";
            for(int i=0;i<keys.length;i++)underline(rows[i],keys[i].equals(current));
        };
        for(int i=0;i<labels.length;i++){
            final String key=keys[i];
            TextView row=rows[i]=row(a,labels[i]);
            fields.addView(row,new LinearLayout.LayoutParams(-1,Ui.dp(a,ROW_DP)));
            row.setOnClickListener(v->{prefs.edit().putString(fieldKey,key).apply();render.run();changed.run();});
        }
        render.run();
        LinearLayout directions=new LinearLayout(a);
        directions.setPadding(Ui.dp(a,8),Ui.dp(a,4),Ui.dp(a,8),Ui.dp(a,8));
        body.addView(directions);
        boolean asc=prefs.getBoolean(directionKey,defaultAscending);
        for(boolean ascending:new boolean[]{true,false}){
            TextView direction=row(a,ascending?"升序":"降序");
            direction.setTextSize(14);
            direction.setGravity(Gravity.CENTER);
            underline(direction,asc==ascending);
            styleDirection(a,direction,asc==ascending);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,Ui.dp(a,40),1);
            if(ascending)size.rightMargin=Ui.dp(a,6);
            directions.addView(direction,size);
            direction.setOnClickListener(v->{prefs.edit().putBoolean(directionKey,ascending).apply();changed.run();popup.dismiss();});
        }
        popup.showAsDropDown(anchor,0,0,Gravity.END);
        return popup;
    }

    static PopupWindow choose(Activity a,View anchor,String[] labels,int current,IntConsumer selected){
        return choose(a,anchor,labels,current,Gravity.START,null,selected);
    }

    static PopupWindow choose(Activity a,View anchor,String[] labels,int current,int gravity,Submenu submenu,IntConsumer selected){
        return choose(a,anchor,null,labels,current,gravity,submenu,selected);
    }

    static PopupWindow choose(Activity a,View anchor,String title,String[] labels,int current,int gravity,Submenu submenu,IntConsumer selected){
        int expandable=submenu==null?-1:submenu.row;
        PopupWindow[] child={null};
        PopupWindow popup=choices(a,title,labels,current,expandable,MENU_DP,(parent,index,row)->{
            if(index==expandable){
                if(child[0]!=null)child[0].dismiss();
                if(title==null)child[0]=showSubmenu(a,anchor,parent,row,submenu);
                else{
                    int width=parent.getWidth();
                    parent.dismiss();
                    PopupWindow columns=choices(a,"网格列数",submenu.labels,submenu.current,-1,MENU_DP,(panel,choice,view)->{
                        panel.dismiss();
                        submenu.selected.accept(choice);
                    });
                    columns.setWidth(width);
                    columns.showAsDropDown(anchor,0,0,gravity);
                }
            }else{
                parent.dismiss();
                selected.accept(index);
            }
        });
        popup.setOnDismissListener(()->{if(child[0]!=null)child[0].dismiss();});
        popup.showAsDropDown(anchor,0,0,gravity);
        return popup;
    }

    private interface ChoiceClick {
        void click(PopupWindow popup,int index,View row);
    }

    private static PopupWindow choices(Activity a,String title,String[] labels,int current,int expandable,int minimumDp,ChoiceClick clicked){
        LinearLayout rows=TagUi.column(a);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(rows);
        PopupWindow popup=panel(a,scroll,Math.max(Ui.dp(a,minimumDp),width(a,labels,expandable)));
        int maxHeight=Ui.dp(a,Math.max(88,a.getResources().getConfiguration().screenHeightDp-112));
        if(title!=null){
            TextView heading=row(a,title);
            heading.setTextSize(14);
            heading.setTextColor(a.getColor(R.color.muted));
            heading.setBackground(null);
            heading.setFocusable(false);
            rows.addView(heading,new LinearLayout.LayoutParams(-1,Ui.dp(a,36)));
            SettingsUi.divider(rows);
        }
        if(labels.length*Ui.dp(a,ROW_DP)+(title==null?0:Ui.dp(a,37))>maxHeight)popup.setHeight(maxHeight);
        for(int i=0;i<labels.length;i++){
            final int index=i;
            TextView row=row(a,labels[i]);
            underline(row,current==i);
            if(i==expandable){
                ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("submenu",a.getColor(R.color.text));
                int size=Ui.dp(a,ARROW_DP);arrow.setBounds(0,0,size,size);
                row.setCompoundDrawablesRelative(null,null,arrow,null);
                row.setCompoundDrawablePadding(Ui.dp(a,4));
            }
            rows.addView(row,new LinearLayout.LayoutParams(-1,Ui.dp(a,ROW_DP)));
            row.setOnClickListener(v->clicked.click(popup,index,row));
        }
        return popup;
    }

    private static PopupWindow showSubmenu(Activity a,View anchor,PopupWindow parent,View row,Submenu submenu){
        PopupWindow child=choices(a,null,submenu.labels,submenu.current,-1,SUBMENU_DP,(popup,index,view)->{
            popup.dismiss();
            parent.dismiss();
            submenu.selected.accept(index);
        });
        Rect frame=new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        if(frame.width()<=0)frame.set(0,0,a.getResources().getDisplayMetrics().widthPixels,
                a.getResources().getDisplayMetrics().heightPixels);
        int[] anchorLocation=new int[2],rowLocation=new int[2];
        anchor.getLocationOnScreen(anchorLocation);
        row.getLocationOnScreen(rowLocation);
        int left=row.getWidth()>0?rowLocation[0]:anchorLocation[0]+anchor.getWidth()-parent.getWidth();
        int right=left+parent.getWidth();
        Rect bounds=submenuBounds(frame,left,right,child.getWidth(),width(a,submenu.labels,-1));
        child.setWidth(bounds.width());
        child.showAsDropDown(anchor,bounds.left-anchorLocation[0],
                rowLocation[1]-anchorLocation[1]-anchor.getHeight(),Gravity.LEFT);
        return child;
    }

    static Rect submenuBounds(Rect frame,int left,int right,int preferredWidth,int contentWidth){
        int width=Math.min(preferredWidth,frame.width());
        int roomRight=frame.right-right,roomLeft=left-frame.left;
        if(roomRight>=width)return new Rect(right,frame.top,right+width,frame.bottom);
        if(roomLeft>=Math.min(contentWidth,width)){
            width=Math.min(width,roomLeft);
            return new Rect(left-width,frame.top,left,frame.bottom);
        }
        if(roomRight>=Math.min(contentWidth,width)){
            width=Math.min(width,roomRight);
            return new Rect(right,frame.top,right+width,frame.bottom);
        }
        // Narrow windows may only fit both menus with some overlap.
        int x=roomLeft>=roomRight?left-width:right;
        x=Math.max(frame.left,Math.min(x,frame.right-width));
        return new Rect(x,frame.top,x+width,frame.bottom);
    }

    private static int labelWidth(Activity a,String label){
        Paint paint=new Paint();
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,TEXT_SP,a.getResources().getDisplayMetrics()));
        return (int)Math.ceil(paint.measureText(label))+Ui.dp(a,2*PADDING_DP);
    }
    private static int width(Activity a,String[] labels,int expandable){
        int width=0;
        for(int i=0;i<labels.length;i++)
            width=Math.max(width,labelWidth(a,labels[i])+(i==expandable?Ui.dp(a,ARROW_DP+4):0));
        return width;
    }
    static PopupWindow panel(Activity a,View body,int width){
        width=Math.min(width,a.getResources().getDisplayMetrics().widthPixels-Ui.dp(a,16));
        PopupWindow popup=new PopupWindow(body,width,-2,true);
        popup.setBackgroundDrawable(new ColorDrawable(a.getColor(R.color.popup_panel)));
        popup.setOutsideTouchable(true);
        popup.setElevation(Ui.dp(a,8));
        return popup;
    }

    static TextView row(Activity a,String label){
        TextView view=new TextView(a);
        view.setText(label);
        view.setTextSize(TEXT_SP);
        view.setTextColor(a.getColor(R.color.text));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setPadding(Ui.dp(a,PADDING_DP),0,Ui.dp(a,PADDING_DP),0);
        TypedValue ripple=new TypedValue();
        if(a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,ripple,true))
            view.setBackgroundResource(ripple.resourceId);
        view.setFocusable(true);
        return view;
    }

    static void styleDirection(Activity a,TextView view,boolean active){
        view.setTextSize(14);
        view.setGravity(Gravity.CENTER);
        underline(view,active);
        GradientDrawable fill=new GradientDrawable();
        fill.setColor(a.getColor(R.color.surface2));
        fill.setCornerRadius(Ui.dp(a,3));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(a.getColor(R.color.line)),fill,null));
    }

    static void underline(TextView view,boolean active){
        view.setPaintFlags(active?view.getPaintFlags()|Paint.UNDERLINE_TEXT_FLAG
                :view.getPaintFlags()&~Paint.UNDERLINE_TEXT_FLAG);
        view.setSelected(active);
    }

    private ToolbarChoices(){}
}
