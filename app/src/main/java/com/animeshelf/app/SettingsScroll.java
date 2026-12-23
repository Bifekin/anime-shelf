package com.animeshelf.app;

import android.content.Context;
import android.graphics.Color;
import androidx.core.graphics.ColorUtils;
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
    private ThemeSpec lastTheme, reading;

    // Share one contrast floor across the list instead of drawing one plate per caption.
    // A private rendering copy leaves the actual slider and other windows unchanged.
    ThemeSpec readable(ThemeSpec spec){
        if(spec==null||!spec.enhance)return spec;
        if(spec==lastTheme)return reading;
        lastTheme=spec;
        reading=spec;
        GalleryTone tone=GalleryTone.of(getContext());
        boolean light=Ui.isLight(getContext());
        int opacity=spec.opacity;
        while(opacity<100&&ColorUtils.calculateContrast(light?Color.BLACK:Color.WHITE,
                ThemeSurface.limit(tone.page,spec.mask,tone.settings,opacity,light))<6){
            opacity=Math.min(100,opacity+3);
        }
        if(opacity!=spec.opacity){
            reading=spec.copy();
            reading.opacity=opacity;
        }
        return reading;
    }

    @Override protected void onMeasure(int w,int h){
        int extra=Math.max(0,(MeasureSpec.getSize(w)-Ui.dp(getContext(),640))/2);
        if(body.getPaddingLeft()!=extra)
            body.setPadding(extra,0,extra,body.getPaddingBottom());
        super.onMeasure(w,h);
    }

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
            result.putInt("index",i);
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
            int nearest=-1;
            int was=anchor.getInt("index",-1);
            for(int i=0;i<body.getChildCount();i++){
                View row=body.getChildAt(i);
                if(row.getVisibility()!=VISIBLE||!keys.containsKey(row))continue;
                if(key.equals(keys.get(row))){nearest=i;break;}
                if(was>=0&&(nearest<0||Math.abs(i-was)<Math.abs(nearest-was)))nearest=i;
            }
            if(nearest>=0)y=body.getChildAt(nearest).getTop()-anchor.getInt("offset");
        }
        scrollTo(0,y);
        // A temporary tall window or a pending summary can clamp the requested scroll.
        // Retry on the next layout unless the user has since scrolled elsewhere.
        if(getScrollY()<y)pending=anchor;
    }
}
