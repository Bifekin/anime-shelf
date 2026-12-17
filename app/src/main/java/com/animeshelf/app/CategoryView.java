package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.widget.GridView;
import android.widget.PopupWindow;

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
        String[] modes={"网格视图",this==TAGS?"增强列表视图":"列表视图","大缩略图"};
        ToolbarChoices.Submenu grid=new ToolbarChoices.Submenu(GRID,new String[]{"2 列","3 列","4 列"},
                current==GRID?columns(prefs,a)-2:-1,choice->{
                    prefs.edit().putInt(key+"View",GRID).putInt(key+"Columns",choice+2).apply();
                    changed.run();
                });
        return ToolbarChoices.choose(a,anchor,"更改视图",modes,current,Gravity.END,grid,mode->{
            int stored=this==TAGS?mode+1:mode;
            prefs.edit().putInt(key+"View",stored).apply();
            changed.run();
        });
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
