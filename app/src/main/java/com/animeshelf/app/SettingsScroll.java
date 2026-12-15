package com.animeshelf.app;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.IdentityHashMap;

/** Per-page viewport. Row keys survive translation and insertion of optional settings. */
final class SettingsScroll extends ScrollView {
    final LinearLayout body;
    private final IdentityHashMap<View,String> keys=new IdentityHashMap<>();
    private Bundle pending;

    public SettingsScroll(Context context){
        super(context);
        body=TagUi.column(context);
        body.setPadding(0,0,0,Ui.dp(context,16));
        addView(body);
    }

    void restorePosition(Bundle position){
        pending=position;
    }

    void identify(View row,String key){
        keys.put(row,key);
    }

    Bundle position(){
        if(pending!=null)return pending;
        int y=getScrollY();
        if(y<=0)return null;
        Bundle result=new Bundle();
        result.putInt("scroll",y);
        for(int i=0;i<body.getChildCount();i++){
            View row=body.getChildAt(i);
            if(row.getBottom()<=y||row.getVisibility()!=VISIBLE)continue;
            if(row.getTop()>=y+getHeight())break;
            String key=keys.get(row);
            if(key==null)continue;
            result.putString("row",key);
            result.putInt("offset",row.getTop()-y);
            break;
        }
        return result;
    }

    @Override protected void onScrollChanged(int x,int y,int oldX,int oldY){
        super.onScrollChanged(x,y,oldX,oldY);
        if(y!=oldY)pending=null;
    }

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        // Read the old geometry before delayed model/cache summaries change row heights.
        Bundle anchor=position();
        super.onLayout(changed,left,top,right,bottom);
        if(anchor==null||getHeight()==0)return;
        pending=null;
        int y=anchor.getInt("scroll");
        String key=anchor.getString("row");
        if(key!=null){
            for(int i=0;i<body.getChildCount();i++){
                View row=body.getChildAt(i);
                if(key.equals(keys.get(row))&&row.getVisibility()==VISIBLE){
                    y=row.getTop()-anchor.getInt("offset");
                    break;
                }
            }
        }
        scrollTo(0,y);
        // A temporary tall window or a pending summary can clamp the requested scroll.
        // Retry on the next layout unless the user has since scrolled elsewhere.
        if(getScrollY()<y)pending=anchor;
    }
}
