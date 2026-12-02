package com.animeshelf.app;

import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;

/** One set of artwork and proportions for the gallery and its order editor. */
public final class ThumbnailDecorations {
    private static final int[] BADGES={R.id.badgeFav,R.id.badgeTags,R.id.badgeModelRead,R.id.badgeMetadataPending,R.id.badgeOffline};
    private static final String[] SYMBOLS={"heart","tag","modelRead","sync","offline"};

    static int side(GridView grid,int columns){
        int width=grid.getWidth()>0?grid.getWidth():grid.getResources().getDisplayMetrics().widthPixels;
        return Math.max(1,(width-grid.getPaddingLeft()-grid.getPaddingRight()-grid.getHorizontalSpacing()*(columns-1))/columns);
    }
    static int scale(View tile,int side,int dp){
        int base=Ui.dp(tile.getContext(),132);
        return Math.max(1,Math.round(Ui.dp(tile.getContext(),dp)*Math.min(1f,(float)side/base)));
    }
    public static void initialize(View tile){
        for(int i=0;i<BADGES.length;i++){
            ImageView badge=tile.findViewById(BADGES[i]);
            badge.setImageDrawable(new MediaSymbols(SYMBOLS[i],true,true));
        }
    }
    public static void bind(View tile,Models.MediaItem item,int side,boolean showRating,boolean visible){
        LinearLayout state=tile.findViewById(R.id.badgeStateRow);
        state.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
        int badgeSize=scale(tile,side,18),inset=scale(tile,side,2);
        FrameLayout.LayoutParams stateSize=(FrameLayout.LayoutParams)state.getLayoutParams();
        if(stateSize.leftMargin!=inset){
            stateSize.setMargins(inset,inset,inset,inset);
            state.setLayoutParams(stateSize);
        }
        boolean[] flags={item.favorite,item.hasTags,item.modelRead,item.metadataPending,item.offline};
        for(int i=0;i<BADGES.length;i++){
            View badge=tile.findViewById(BADGES[i]);
            ViewGroup.LayoutParams size=badge.getLayoutParams();
            if(size.width!=badgeSize||size.height!=badgeSize){
                size.width=badgeSize;size.height=badgeSize;
                badge.setLayoutParams(size);
            }
            badge.setVisibility(flags[i]?View.VISIBLE:View.GONE);
        }
        tile.findViewById(R.id.badgeMetadataPending).setContentDescription(
                "FAILED".equals(item.metadataSaveState)?"元数据保存失败，仍待保存"
                :"CONFLICT".equals(item.metadataSaveState)?"元数据冲突，待处理":"元数据待保存");
        TextView video=tile.findViewById(R.id.badgeVideo);
        FrameLayout.LayoutParams videoSize=(FrameLayout.LayoutParams)video.getLayoutParams();
        int videoTop=scale(tile,side,item.favorite||item.hasTags||item.modelRead||item.metadataPending||item.offline?22:6);
        if(videoSize.topMargin!=videoTop){videoSize.topMargin=videoTop;video.setLayoutParams(videoSize);}
        video.setText("视频");
        video.setVisibility(visible&&item.video&&!item.offline?View.VISIBLE:View.GONE);
        TextView rating=tile.findViewById(R.id.badgeRating);
        ViewGroup.LayoutParams ratingSize=rating.getLayoutParams();
        int ratingHeight=scale(tile,side,22);
        if(ratingSize.height!=ratingHeight){ratingSize.height=ratingHeight;rating.setLayoutParams(ratingSize);}
        rating.setText(item.rating>0?String.join("",Collections.nCopies(Math.min(5,item.rating),"★")):"");
        rating.setContentDescription("评分："+item.rating+" 星");
        rating.setVisibility(visible&&showRating&&item.rating>0?View.VISIBLE:View.GONE);
    }
}
