package com.animeshelf.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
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
        bindStackBadge(badge,cellSide,label,primary,expanded,memberColor,true);
    }

    public static void bindStackBadge(TextView badge,int cellSide,String label,boolean primary,
                                      boolean expanded,int memberColor,boolean showCount){
        boolean member=memberColor!=0;
        boolean count=!primary&&!expanded&&!member;
        if(count&&!showCount)label="⧉";
        int stateKey=(cellSide<<4)|(showCount?8:0)|(member?4:0)|(primary?2:0)|(expanded?1:0);
        boolean changed=!(badge.getTag() instanceof Integer previous)||previous!=stateKey
                ||(member&&badge.getCurrentTextColor()!=memberColor);
        if(changed){
            badge.setTag(stateKey);
            boolean compact=!count||!showCount;
            int height=scale(badge,cellSide,18);
            FrameLayout.LayoutParams position=(FrameLayout.LayoutParams)badge.getLayoutParams();
            int width=compact?height:ViewGroup.LayoutParams.WRAP_CONTENT;
            int margin=scale(badge,cellSide,3);
            if(position.height!=height||position.width!=width||position.topMargin!=margin){
                position.height=height;
                position.width=width;
                position.topMargin=margin;
                position.setMarginEnd(margin);
                badge.setLayoutParams(position);
            }
            int padding=compact?0:scale(badge,cellSide,3);
            if(badge.getPaddingLeft()!=padding)badge.setPadding(padding,0,padding,0);
            // This glyph scales with the artwork, just like the stars and status row.
            badge.setTextSize(TypedValue.COMPLEX_UNIT_PX,height*(primary?11f:10f)/18f);
            badge.setMaxWidth(compact?height:Math.max(height,stackSpace(cellSide)-margin));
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
        boolean newLabel=!TextUtils.equals(badge.getText(),label);
        if(changed||newLabel){
            // Preserve the full count on very large stacks. Only measure on a changed badge.
            float scale=1f;
            if(count&&showCount){
                int available=badge.getMaxWidth()-badge.getPaddingLeft()-badge.getPaddingRight();
                float width=badge.getPaint().measureText(label)/badge.getTextScaleX();
                scale=Math.min(1f,Math.max(1,available-1)/Math.max(1f,width));
            }
            if(Math.abs(badge.getTextScaleX()-scale)>.001f)badge.setTextScaleX(scale);
            if(newLabel)badge.setText(label);
        }
    }

    private static int stackSpace(int side){return Math.round(side*.38f);}

    private static final class BadgeViews {
        final LinearLayout state;
        final ImageView[] badges=new ImageView[BADGES.length];
        final TextView video,rating;
        int side=-1,videoTop,videoTopWithStatus,iconSize,rowSpace,videoHeight,videoPadding;
        boolean dense,inlineVideo;
        MediaSymbols pending,conflict,failed;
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
        for(int i=0;i<BADGES.length;i++){
            var icon=new MediaSymbols(SYMBOLS[i],true,true);
            if(i==3)views.pending=icon;
            views.badges[i].setImageDrawable(icon);
        }
        views.video.setContentDescription("视频");
        views.video.setGravity(Gravity.CENTER);
        views.video.setIncludeFontPadding(false);
        views.video.setSingleLine(true);
    }

    public static void bind(View tile,Models.MediaItem item,int side,boolean showRating,boolean visible){
        bind(tile,item,side,showRating,visible,MediaOverlay.ALL);
    }

    public static void bind(View tile,Models.MediaItem item,int side,boolean showRating,boolean visible,int badgeMask){
        BadgeViews views=(BadgeViews)tile.getTag(R.id.badgeStateRow);
        if(views==null){
            initialize(tile);
            views=(BadgeViews)tile.getTag(R.id.badgeStateRow);
        }
        views.state.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
        boolean favorite=item.favorite&&(badgeMask&MediaOverlay.FAVORITE)!=0;
        boolean tags=item.hasTags&&(badgeMask&MediaOverlay.TAGS)!=0;
        boolean model=item.modelRead&&(badgeMask&MediaOverlay.MODEL)!=0;
        boolean pending=item.metadataPending&&(badgeMask&MediaOverlay.METADATA)!=0;
        int count=(favorite?1:0)+(tags?1:0)+(model?1:0)+(pending?1:0)+(item.offline?1:0);
        if(views.side!=side){
            views.side=side;
            int inset=scale(tile,side,2);
            views.iconSize=scale(tile,side,18);
            views.rowSpace=side-stackSpace(side)-inset;
            FrameLayout.LayoutParams stateSize=(FrameLayout.LayoutParams)views.state.getLayoutParams();
            if(stateSize.leftMargin!=inset){
                stateSize.setMargins(inset,inset,inset,inset);
                views.state.setLayoutParams(stateSize);
            }
            views.videoTop=scale(tile,side,6);
            views.videoTopWithStatus=scale(tile,side,22);
            views.dense=side<Ui.dp(tile.getContext(),92);
            views.videoHeight=scale(tile,side,views.dense?27:19);
            views.videoPadding=scale(tile,side,views.dense?5:6);
            ViewGroup.LayoutParams ratingSize=views.rating.getLayoutParams();
            int ratingHeight=scale(tile,side,22);
            if(ratingSize.height!=ratingHeight){
                ratingSize.height=ratingHeight;
                views.rating.setLayoutParams(ratingSize);
            }
        }
        boolean video=visible&&item.video&&!item.offline&&(badgeMask&MediaOverlay.VIDEO)!=0;
        boolean rating=visible&&showRating&&item.rating>0&&(badgeMask&MediaOverlay.RATING)!=0;
        // On a short natural-aspect tile the second lane may be occupied by the stars.
        // In that case put a compact play glyph at the end of the status row.
        int videoTop=count>0?views.videoTopWithStatus:views.videoTop;
        boolean inline=false;
        if(video&&tile.getLayoutParams()!=null){
            var stars=(FrameLayout.LayoutParams)views.rating.getLayoutParams();
            int height=tile.getLayoutParams().height;
            inline=height>0&&stars.bottomMargin>0
                    &&videoTop+views.videoHeight+stars.bottomMargin+(rating?stars.height:0)>height;
        }
        int slots=count+(inline?1:0);
        int iconSize=slots>=4?Math.min(views.iconSize,Math.max(1,views.rowSpace/slots)):views.iconSize;
        if(views.badges[0].getLayoutParams().width!=iconSize){
            for(ImageView badge:views.badges){
                ViewGroup.LayoutParams size=badge.getLayoutParams();
                size.width=size.height=iconSize;
                badge.setLayoutParams(size);
            }
        }
        views.badges[0].setVisibility(favorite?View.VISIBLE:View.GONE);
        views.badges[1].setVisibility(tags?View.VISIBLE:View.GONE);
        views.badges[2].setVisibility(model?View.VISIBLE:View.GONE);
        views.badges[3].setVisibility(pending?View.VISIBLE:View.GONE);
        views.badges[4].setVisibility(item.offline?View.VISIBLE:View.GONE);
        if(pending)bindMetadata(views,item.metadataSaveState);

        if(video){
            var lp=(FrameLayout.LayoutParams)views.video.getLayoutParams();
            int height=inline?iconSize:views.videoHeight;
            int start=inline?((FrameLayout.LayoutParams)views.state.getLayoutParams()).leftMargin:views.videoTop;
            int top=inline?start:videoTop;
            if(inline)start+=count*iconSize;
            int pad=inline?0:views.videoPadding;
            if(lp.height!=height||views.inlineVideo!=inline||views.video.getPaddingLeft()!=pad){
                views.inlineVideo=inline;
                boolean play=inline||views.dense;
                views.video.setText(play?"▶︎":"视频");
                views.video.setTextSize(TypedValue.COMPLEX_UNIT_PX,height*(inline?.78f:play?.66f:.55f));
                views.video.setPadding(pad,0,pad,0);
                lp.width=inline?height:ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.height=height;
            }
            if(lp.topMargin!=top||lp.getMarginStart()!=start||lp.getMarginEnd()!=0){
                lp.topMargin=top;
                lp.setMarginStart(start);
                lp.setMarginEnd(0);
                lp.bottomMargin=0;
                views.video.setLayoutParams(lp);
            }
        }
        views.video.setVisibility(video?View.VISIBLE:View.GONE);

        if(rating&&views.lastRating!=item.rating){
            views.lastRating=item.rating;
            views.rating.setText(STARS[Math.max(0,Math.min(5,item.rating))]);
            views.rating.setContentDescription("评分："+item.rating+" 星");
        }
        views.rating.setVisibility(rating?View.VISIBLE:View.GONE);
    }

    private static void bindMetadata(BadgeViews views,String state){
        String description="元数据待保存";
        MediaSymbols icon=views.pending;
        if("FAILED".equals(state)){
            if(views.failed==null)views.failed=new MediaSymbols("saveFailed",true,true);
            icon=views.failed;
            description="元数据保存失败，仍待保存";
        }else if("CONFLICT".equals(state)){
            if(views.conflict==null)views.conflict=new MediaSymbols("saveConflict",true,true);
            icon=views.conflict;
            description="元数据冲突，待处理";
        }
        ImageView badge=views.badges[3];
        if(badge.getDrawable()!=icon)badge.setImageDrawable(icon);
        if(!TextUtils.equals(badge.getContentDescription(),description))badge.setContentDescription(description);
    }
}
