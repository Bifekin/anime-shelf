package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;

/** Presentation options for the collection cards on the main screens. */
enum CategoryView {
    FOLDERS("folder",2), ALBUMS("album",3), TAGS("tag",2), RATINGS("rating",3), MODEL_RECOMMENDATIONS("modelRecommendations",2);

    static final int GRID=0, LIST=1, LARGE=2;
    private final String key;
    private final int defaultColumns;

    CategoryView(String key,int defaultColumns){
        this.key=key;
        this.defaultColumns=defaultColumns;
    }

    int configure(GridView grid){
        SharedPreferences prefs=preferences(grid.getContext());
        int mode=mode(prefs);
        grid.setNumColumns(mode==GRID?columns(prefs,grid.getContext()):1);
        return mode;
    }

    int configure(androidx.recyclerview.widget.RecyclerView grid){
        SharedPreferences prefs=preferences(grid.getContext());
        int mode=mode(prefs);
        int span=mode==GRID?columns(prefs,grid.getContext()):1;
        androidx.recyclerview.widget.RecyclerView.LayoutManager lm=grid.getLayoutManager();
        if(lm instanceof androidx.recyclerview.widget.GridLayoutManager){
            androidx.recyclerview.widget.GridLayoutManager glm=(androidx.recyclerview.widget.GridLayoutManager)lm;
            if(glm.getSpanCount()!=span)glm.setSpanCount(span);
        }else{
            grid.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(grid.getContext(),span));
        }
        return mode;
    }

    int columnCount(Context context){
        SharedPreferences prefs=preferences(context);
        return mode(prefs)==GRID?columns(prefs,context):1;
    }

    PopupWindow show(Activity a,Runnable changed){
        return show(a,a.findViewById(R.id.btnView),changed);
    }
    PopupWindow show(Activity a,View anchor,Runnable changed){
        SharedPreferences prefs=preferences(a);
        int current=mode(prefs);
        int activeColumns=current==GRID?columns(prefs,a):0;
        SearchStyle ui=new SearchStyle(a);
        ScrollView scroll=new ScrollView(a);
        LinearLayout box=TagUi.column(a);
        scroll.addView(box);
        box.setPadding(ui.dp(12),ui.dp(10),ui.dp(12),ui.dp(12));
        var title=ui.text("更改视图",14,ui.ink,true);
        title.setAccessibilityHeading(true);
        box.addView(title);
        SearchWrap grid=new SearchWrap(a),other=new SearchWrap(a);
        grid.setPadding(0,ui.dp(9),0,ui.dp(8));
        box.addView(grid);
        box.addView(other);
        PopupWindow popup=ToolbarChoices.panel(a,scroll,ui.dp(320));
        for(int count=2;count<=4;count++){
            int value=count;
            choice(grid,count+" 列",activeColumns==count,popup,changed,
                    ()->prefs.edit().putInt(key+"View",GRID).putInt(key+"Columns",value).apply());
        }
        choice(other,this==TAGS?"增强列表视图":"列表视图",current==LIST,popup,changed,()->setMode(prefs,LIST));
        choice(other,"大缩略图",current==LARGE,popup,changed,()->setMode(prefs,LARGE));
        int free=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);
        box.measure(free,free);
        popup.setWidth(Math.min(popup.getWidth(),Math.max(ui.dp(192),box.getMeasuredWidth())));
        int max=ui.dp(Math.max(88,a.getResources().getConfiguration().screenHeightDp-112));
        box.measure(View.MeasureSpec.makeMeasureSpec(popup.getWidth(),View.MeasureSpec.EXACTLY),
                free);
        if(box.getMeasuredHeight()>max)popup.setHeight(max);
        popup.showAsDropDown(anchor,0,0,Gravity.END);
        return popup;
    }

    private void setMode(SharedPreferences prefs,int value){
        prefs.edit().putInt(key+"View",this==TAGS?value+1:value).apply();
    }

    private static void choice(SearchWrap row,String label,boolean active,PopupWindow popup,Runnable changed,Runnable save){
        var button=new android.widget.TextView(row.getContext());
        button.setText(label);
        ActionStyle.choice(button,active);
        ActionStyle.compactSize(button,52,34);
        button.setOnClickListener(v->{
            popup.dismiss();
            save.run();
            if(!active)changed.run();
        });
        row.addView(button,Ui.lp(-2,-2));
    }

    private int mode(SharedPreferences prefs){
        int stored=prefs.getInt(key+"View",GRID);
        if(this==TAGS){
            // The former basic and enhanced tag lists both map to the enhanced list.
            if(stored==1||stored==2)return LIST;
            return stored==3?LARGE:GRID;
        }
        return stored==LIST||stored==LARGE?stored:GRID;
    }

    private int columns(SharedPreferences prefs,Context context){
        if(!prefs.contains(key+"Columns")&&context.getResources().getConfiguration().screenWidthDp>=720)return 4;
        return Math.min(4,Math.max(2,prefs.getInt(key+"Columns",defaultColumns)));
    }

    private SharedPreferences preferences(Context context){
        return context.getSharedPreferences("display",0);
    }
}
