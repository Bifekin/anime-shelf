package com.animeshelf.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.text.TextUtils;

/** One set of artwork and proportions for the gallery and its order editor. */
public final class ThumbnailDecorations {
    private static final int[] BADGES={R.id.badgeFav,R.id.badgeTags,R.id.badgeModelRead,R.id.badgeMetadataPending,R.id.badgeOffline};
    private static final String[] SYMBOLS={"heart","tag","modelRead","sync","offline"};
    private static final String[] STARS={"","★","★★","★★★","★★★★","★★★★★"};

    static int side(GridView grid,int columns){
        int width=grid.getWidth()>0?grid.getWidth():grid.getResources().getDisplayMetrics().widthPixels;
        return Math.max(1,(width-grid.getPaddingLeft()-grid.getPaddingRight()-grid.getHorizontalSpacing()*(columns-1))/columns);
    }
    static int scale(View tile,int side,int dp){
        int base=Ui.dp(tile.getContext(),132);
        return Math.max(1,Math.round(Ui.dp(tile.getContext(),dp)*Math.min(1f,(float)side/base)));
    }
    public static TextView stackBadge(FrameLayout parent){
        var context=parent.getContext();
        TextView badge=new TextView(context);
        badge.setGravity(Gravity.CENTER);
        badge.setSingleLine(true);
        badge.setFocusable(false);
        badge.setClickable(false);
        badge.setLongClickable(false);
        badge.setIncludeFontPadding(false);
        badge.setTypeface(badge.getTypeface(),Typeface.BOLD);
        badge.setShadowLayer(2f,0f,1f,0xcc000000);
        GradientDrawable background=new GradientDrawable();
        background.setColor(0xdb2544a0);
        badge.setBackground(background);
        FrameLayout.LayoutParams position=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END);
        position.topMargin=Ui.dp(context,3);
        position.setMarginEnd(Ui.dp(context,3));
        parent.addView(badge,position);
        return badge;
    }

    public static void bindStackBadge(TextView badge,int cellSide,String label,boolean primary,boolean expanded){
        bindStackBadge(badge,cellSide,label,primary,expanded,0);
    }

    public static void bindStackBadge(TextView badge,int cellSide,String label,boolean primary,boolean expanded,int memberColor){
        boolean member=memberColor!=0;
        int stateKey=(cellSide<<3)|(member?4:0)|(primary?2:0)|(expanded?1:0);
        if(!(badge.getTag() instanceof Integer previous)||previous!=stateKey
                ||(member&&badge.getCurrentTextColor()!=memberColor)){
            badge.setTag(stateKey);
            boolean compact=primary||expanded||member;
            int height=scale(badge,cellSide,18);
            FrameLayout.LayoutParams position=(FrameLayout.LayoutParams)badge.getLayoutParams();
            int width=compact?height:ViewGroup.LayoutParams.WRAP_CONTENT;
            if(position.height!=height||position.width!=width){
                position.height=height;
                position.width=width;
                badge.setLayoutParams(position);
            }
            int padding=compact?0:scale(badge,cellSide,5);
            if(badge.getPaddingLeft()!=padding)badge.setPadding(padding,0,padding,0);
            float scale=(float)height/Ui.dp(badge.getContext(),18);
            badge.setTextSize((primary?11:10)*scale);
            boolean collapse=expanded&&!primary&&!member;
            var background=(GradientDrawable)badge.getBackground();
            background.setColor(member?0xcc141b2d:collapse?0xe00e7490:0xdb2544a0);
            int stroke=member?(memberColor&0x00ffffff)|0xcc000000:collapse?0xd1a5f3fc:0xc7bad4ff;
            background.setStroke(Ui.dp(badge.getContext(),1),stroke);
            badge.setTextColor(member?memberColor:primary?0xffffe08c:Color.WHITE);
            badge.setContentDescription(primary?"主图":member?"堆叠成员":null);
            badge.setImportantForAccessibility(primary||member?View.IMPORTANT_FOR_ACCESSIBILITY_YES:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            background.setCornerRadius(height/2f);
        }
        if(!TextUtils.equals(badge.getText(),label))badge.setText(label);
    }

    private static final class BadgeViews {
        final LinearLayout state;
        final ImageView[] badges=new ImageView[BADGES.length];
        final TextView video,rating;
        int side=-1;
        int lastRating=Integer.MIN_VALUE;

        BadgeViews(View tile){
            state=tile.findViewById(R.id.badgeStateRow);
            video=tile.findViewById(R.id.badgeVideo);
            rating=tile.findViewById(R.id.badgeRating);
            for(int i=0;i<BADGES.length;i++)badges[i]=tile.findViewById(BADGES[i]);
        }
    }

    public static void initialize(View tile){
        BadgeViews views=new BadgeViews(tile);
        tile.setTag(R.id.badgeStateRow,views);
        for(int i=0;i<BADGES.length;i++)views.badges[i].setImageDrawable(new MediaSymbols(SYMBOLS[i],true,true));
        views.video.setText("视频");
    }

    public static void bind(View tile,Models.MediaItem item,int side,boolean showRating,boolean visible){
        BadgeViews views=(BadgeViews)tile.getTag(R.id.badgeStateRow);
        if(views==null){
            initialize(tile);
            views=(BadgeViews)tile.getTag(R.id.badgeStateRow);
        }
        views.state.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
        if(views.side!=side){
            views.side=side;
            int badgeSize=scale(tile,side,18),inset=scale(tile,side,2);
            FrameLayout.LayoutParams stateSize=(FrameLayout.LayoutParams)views.state.getLayoutParams();
            if(stateSize.leftMargin!=inset){
                stateSize.setMargins(inset,inset,inset,inset);
                views.state.setLayoutParams(stateSize);
            }
            for(ImageView badge:views.badges){
                ViewGroup.LayoutParams size=badge.getLayoutParams();
                if(size.width!=badgeSize||size.height!=badgeSize){
                    size.width=badgeSize;
                    size.height=badgeSize;
                    badge.setLayoutParams(size);
                }
            }
            ViewGroup.LayoutParams ratingSize=views.rating.getLayoutParams();
            int ratingHeight=scale(tile,side,22);
            if(ratingSize.height!=ratingHeight){
                ratingSize.height=ratingHeight;
                views.rating.setLayoutParams(ratingSize);
            }
        }
        views.badges[0].setVisibility(item.favorite?View.VISIBLE:View.GONE);
        views.badges[1].setVisibility(item.hasTags?View.VISIBLE:View.GONE);
        views.badges[2].setVisibility(item.modelRead?View.VISIBLE:View.GONE);
        views.badges[3].setVisibility(item.metadataPending?View.VISIBLE:View.GONE);
        views.badges[4].setVisibility(item.offline?View.VISIBLE:View.GONE);
        String saveStatus="FAILED".equals(item.metadataSaveState)?"元数据保存失败，仍待保存"
                :"CONFLICT".equals(item.metadataSaveState)?"元数据冲突，待处理":"元数据待保存";
        if(!TextUtils.equals(views.badges[3].getContentDescription(),saveStatus))
            views.badges[3].setContentDescription(saveStatus);

        FrameLayout.LayoutParams videoSize=(FrameLayout.LayoutParams)views.video.getLayoutParams();
        int videoTop=scale(tile,side,item.favorite||item.hasTags||item.modelRead||item.metadataPending||item.offline?22:6);
        if(videoSize.topMargin!=videoTop){
            videoSize.topMargin=videoTop;
            views.video.setLayoutParams(videoSize);
        }
        views.video.setVisibility(visible&&item.video&&!item.offline?View.VISIBLE:View.GONE);

        if(views.lastRating!=item.rating){
            views.lastRating=item.rating;
            views.rating.setText(STARS[Math.max(0,Math.min(5,item.rating))]);
            views.rating.setContentDescription("评分："+item.rating+" 星");
        }
        views.rating.setVisibility(visible&&showRating&&item.rating>0?View.VISIBLE:View.GONE);
    }
}
