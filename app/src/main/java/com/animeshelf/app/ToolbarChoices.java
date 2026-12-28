package com.animeshelf.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.function.IntConsumer;

/** Anchored menus and immediate category ordering. */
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
        String current=prefs.getString(category+"Sort",keys[0]);
        if("album".equals(category)&&"modified".equals(current))current="created";
        if(!java.util.Arrays.asList(keys).contains(current))current=keys[0];
        return sort(a,anchor,category,keys,labels,current,prefs.getBoolean(category+"Ascending",defaultAscending),
                false,changed);
    }

    // Mapping subpages can have a different live order than the last one stored for the category.
    static PopupWindow sort(Activity a,View anchor,String category,String[] keys,String[] labels,
                            String current,boolean ascending,Runnable changed){
        return sort(a,anchor,category,keys,labels,current,ascending,true,changed);
    }

    private static PopupWindow sort(Activity a,View anchor,String category,String[] keys,String[] labels,
                                    String current,boolean ascending,boolean localView,Runnable changed){
        SharedPreferences prefs=a.getSharedPreferences("display",0);
        String fieldKey=category+"Sort",directionKey=category+"Ascending";
        class Choices {
            String selected=current;
            final SortPanel panel=new SortPanel(a,anchor,a.getString(R.string.sf_sort),keys,labels,
                    this::field,this::direction);
            void field(String key){
                selected=key;
                var edit=prefs.edit().putString(fieldKey,key);
                if(localView)edit.putBoolean(directionKey,ascending);
                edit.apply();
                panel.render(selected,ascending,false);
                changed.run();
            }
            void direction(boolean asc){
                var edit=prefs.edit().putBoolean(directionKey,asc);
                if(localView)edit.putString(fieldKey,selected);
                edit.apply();
                changed.run();
            }
        }
        var choices=new Choices();
        choices.panel.render(current,ascending,false);
        return choices.panel.show(anchor,true);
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
            heading.setMinimumHeight(Ui.dp(a,36));
            heading.setAccessibilityHeading(true);
            rows.addView(heading,new LinearLayout.LayoutParams(-1,-2));
            SettingsUi.divider(rows);
        }
        for(int i=0;i<labels.length;i++){
            final int index=i;
            TextView row=row(a,labels[i]);
            if(current>=0||title!=null){
                ActionStyle.sortChoice(row,current==i);
                row.setTextSize(14);
                row.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                row.setPaddingRelative(Ui.dp(a,PADDING_DP),row.getPaddingTop(),
                        Ui.dp(a,PADDING_DP),row.getPaddingBottom());
            }
            row.setSingleLine(false);
            row.setHorizontallyScrolling(false);
            row.setEllipsize(null);
            row.setMinimumHeight(Ui.dp(a,ROW_DP));
            if(i==expandable){
                ToolbarIcons.Icon arrow=new ToolbarIcons.Icon("submenu",row.getCurrentTextColor());
                int size=Ui.dp(a,ARROW_DP);arrow.setBounds(0,0,size,size);
                row.setCompoundDrawablesRelative(null,null,arrow,null);
                row.setCompoundDrawablePadding(Ui.dp(a,4));
            }
            rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            row.setOnClickListener(v->clicked.click(popup,index,row));
        }
        // Scaled or long labels can span multiple lines.
        rows.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        if(rows.getMeasuredHeight()>maxHeight)popup.setHeight(maxHeight);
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
        popup.setBackgroundDrawable(Ui.roundRect(GalleryTone.of(a).card,Ui.dp(a,6)));
        popup.setOutsideTouchable(true);
        popup.setElevation(Ui.dp(a,5));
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

    private ToolbarChoices(){}
}
