package com.animeshelf.app;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;
import java.util.*;

/** Compact viewer panels and independently persisted information rows. */
final class ViewerChrome {
    final ViewerActivity owner;final SharedPreferences prefs;final List<ViewerButton> stars=new ArrayList<>();final ViewerButton quickFavorite;
    private final int ink;
    private static final int FILMSTRIP=7, STACK_STRIP=8, ARROWS=9;
    final String[] keys={"filename","path","resolution","size","megapixels","tags","quickRating","filmstrip","stackStrip","arrows"};
    final String[] labels={"文件名","显示完整路径","分辨率","文件大小","百万像素","标签","快捷评分与收藏","缩略图条","堆叠缩略图条","左右翻页按钮"};
    final boolean[] defaults={true,true,true,true,true,true,true,false,true,false};
    Models.MediaItem media;long[] ids;int index;
    ViewerChrome(ViewerActivity a,int surface){
        owner=a;
        prefs=a.getSharedPreferences("viewer",0);
        ink=GalleryTone.barInk(surface);
        a.findViewById(R.id.viewerToolbar).setBackgroundColor(surface);
        LinearLayout actions=a.findViewById(R.id.viewerActionBar);
        actions.setBackgroundColor(surface);
        ((TextView)a.findViewById(R.id.title)).setTextColor(ink);
        ((TextView)a.findViewById(R.id.counter)).setTextColor(Ui.alpha(ink,208));
        int[] buttons={R.id.btnBack,R.id.btnViewerPanel,R.id.btnMoreViewer,R.id.btnDelete,
                R.id.btnInfo,R.id.btnTag,R.id.btnRating,R.id.btnFav};
        String[] icons={"back","panel","more","trash","info","tag","ratingAction","favoriteAction"};
        for(int n=0;n<buttons.length;n++){
            ViewerButton button=a.findViewById(buttons[n]);
            ActionStyle.icon(button,ink);
            button.glyph(icons[n],false,ink);
        }
        ((ViewerButton)a.findViewById(R.id.btnPrev)).glyph("previous",false);
        ((ViewerButton)a.findViewById(R.id.btnNext)).glyph("next",false);
        LinearLayout quick=a.findViewById(R.id.viewerQuickRating);
        for(int n=1;n<=5;n++){
            final int value=n;
            ViewerButton button=new ViewerButton(a);
            button.setContentDescription("评分 "+n+" 星，按住可滑动调整");
            button.glyph("quickStar",false);
            button.setOnClickListener(v->{if(media!=null)a.quickRating(media.rating==value?0:value);});
            button.setOnTouchListener(this::ratingTouch);
            quick.addView(button,new LinearLayout.LayoutParams(Ui.dp(a,36),Ui.dp(a,48)));
            stars.add(button);
        }
        quickFavorite=new ViewerButton(a);quickFavorite.glyph("quickHeart",false);quickFavorite.setContentDescription("收藏");quickFavorite.setOnClickListener(v->a.findViewById(R.id.btnFav).performClick());LinearLayout.LayoutParams heart=new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48));heart.leftMargin=Ui.dp(a,12);quick.addView(quickFavorite,heart);
        a.findViewById(R.id.btnViewerPanel).setOnClickListener(v->settings());a.findViewById(R.id.viewerTags).setOnClickListener(v->a.findViewById(R.id.btnTag).performClick());int width=a.getResources().getConfiguration().screenWidthDp;
        for(int n=0;n<actions.getChildCount();n++)actions.getChildAt(n).setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a,Math.min(52,width/actions.getChildCount())),Ui.dp(a,48)));


    }
    private long ratingMedia;
    private float ratingDownX;
    private boolean ratingDragged;

    private boolean ratingTouch(View view,MotionEvent event){
        float x=view.getLeft()+event.getX();
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN -> {
                ratingMedia=media==null||!owner.ratingReady()?0:media.id;
                ratingDownX=x;
                ratingDragged=false;
                view.getParent().requestDisallowInterceptTouchEvent(true);
                if(ratingMedia!=0)showStars(ratingAt(x));
            }
            case MotionEvent.ACTION_MOVE -> {
                if(media==null||media.id!=ratingMedia||ratingMedia==0)return true;
                ratingDragged|=Math.abs(x-ratingDownX)>ViewConfiguration.get(owner).getScaledTouchSlop();
                showStars(ratingAt(x));
            }
            case MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                view.getParent().requestDisallowInterceptTouchEvent(false);
                long id=ratingMedia;
                ratingMedia=0;
                if(media==null||media.id!=id)return true;
                showStars(media.rating);
                if(event.getActionMasked()==MotionEvent.ACTION_CANCEL||!owner.ratingReady())return true;
                if(event.getY() < -view.getHeight()||event.getY() > view.getHeight()*2)return true;
                boolean held=event.getEventTime()-event.getDownTime()>=ViewConfiguration.getLongPressTimeout();
                int value=ratingAt(x);
                if(!held&&!ratingDragged&&value==ratingAt(ratingDownX))view.performClick();
                else if(value!=media.rating)owner.quickRating(value);
            }
        }
        return true;
    }

    private int ratingAt(float x){
        for(int i=0;i<stars.size();i++)if(x<stars.get(i).getRight())return i+1;
        return stars.size();
    }

    void updateRating(Models.MediaItem m){
        showStars(m.rating);
        ((ViewerButton)owner.findViewById(R.id.btnRating)).glyph("ratingAction",m.rating>0,ink);
        owner.findViewById(R.id.btnRating).setContentDescription("评分："+m.rating+" 星");
    }
    private void showStars(int rating){
        for(int i=0;i<stars.size();i++)stars.get(i).glyph("quickStar",i<rating);
    }

    boolean on(int n){return prefs.getBoolean(keys[n],defaults[n]||owner.comparingGroup()&&(n==FILMSTRIP||n==ARROWS));}
    boolean stackStripEnabled(){return on(STACK_STRIP);}
    void settings(){if(owner.readOnly())return;boolean[] draft=new boolean[keys.length];for(int n=0;n<draft.length;n++)draft[n]=on(n);new GalleryDialogBuilder(owner).setTitle("大图面板显示").setMultiChoiceItems(labels,draft,(d,n,checked)->draft[n]=checked).setPositiveButton("应用",(d,n)->{SharedPreferences.Editor e=prefs.edit();for(int k=0;k<keys.length;k++)e.putBoolean(keys[k],draft[k]);e.apply();if(media!=null){update(media,ids,index);owner.refreshChrome();}}).setNeutralButton("恢复默认",(d,n)->{SharedPreferences.Editor e=prefs.edit();for(String key:keys)e.remove(key);e.apply();if(media!=null){update(media,ids,index);owner.refreshChrome();}}).setNegativeButton("取消",null).show();}
    void visibility(int id,boolean show){owner.findViewById(id).setVisibility(show?View.VISIBLE:View.GONE);}
    void update(Models.MediaItem m,long[] all,int at){media=m;ids=all;index=at;
        TextView filename=owner.findViewById(R.id.viewerFilename),specs=owner.findViewById(R.id.viewerSpecs),tags=owner.findViewById(R.id.viewerTags);filename.setText(on(1)&&m.path!=null&&!m.path.isEmpty()?m.path:m.name);visibility(R.id.viewerFilename,on(0));
        List<String> details=new ArrayList<>();if(on(2))details.add(m.width+" × "+m.height);if(on(3))details.add(Ui.size(m.size));if(on(4)&&m.width>0&&m.height>0)details.add(String.format(Locale.ROOT,"%.1f MP",(double)m.width*m.height/1000000));specs.setText(String.join(", ",details));visibility(R.id.viewerSpecs,!details.isEmpty());
        List<String> names=owner.viewerTags(m.id);tags.setText(String.join(", ",names));visibility(R.id.viewerTagScroll,on(5)&&!names.isEmpty());visibility(R.id.viewerQuickRating,on(6)&&!owner.readOnly());updateRating(m);quickFavorite.glyph("quickHeart",m.favorite);quickFavorite.setContentDescription(m.favorite?"取消收藏":"收藏");
        ((ViewerButton)owner.findViewById(R.id.btnFav)).glyph("favoriteAction",m.favorite,ink);

        owner.findViewById(R.id.btnFav).setContentDescription(m.favorite?"取消收藏":"收藏");
        visibility(R.id.btnPrev,on(ARROWS));visibility(R.id.btnNext,on(ARROWS));
        owner.findViewById(R.id.btnPrev).setEnabled(at>0);
        owner.findViewById(R.id.btnNext).setEnabled(at+1<all.length);
        if(on(FILMSTRIP)&&!owner.readOnly()){
            ViewerFilmstrip strip=owner.findViewById(R.id.viewerFilmstrip);
            strip.showImage(owner,m,all,at);
        }
    }

    /** Lightweight in-memory tag bar refresh without re-querying SQLite on the main thread. */
    void updateTags(long mediaId,List<String> names){
        if(media==null||media.id!=mediaId)return;
        TextView tags=owner.findViewById(R.id.viewerTags);
        boolean hasTags=names!=null&&!names.isEmpty();
        tags.setText(hasTags?String.join(", ",names):"");
        visibility(R.id.viewerTagScroll,on(5)&&hasTags);
    }
    private ValueAnimator bottomShiftAnimator;

    private void cancelBottomShift(){
        if(bottomShiftAnimator!=null){
            ValueAnimator running=bottomShiftAnimator;
            bottomShiftAnimator=null;
            running.cancel();
        }
    }

    void controls(boolean visible){
        boolean present=owner.hasCurrentMedia(),info=owner.informationVisible&&present,bars=visible&&present;
        boolean browse=!owner.readOnly();
        boolean showActionBar=bars&&browse;
        boolean stripArea=on(FILMSTRIP)||owner.comparingGroup()&&on(ARROWS);
        boolean showFilmstrip=bars&&stripArea&&browse;
        boolean showBottom=present&&(info||showActionBar);

        View infoView=owner.findViewById(R.id.viewerInformation);
        View filmstrip=owner.findViewById(R.id.viewerFilmstrip);
        if(owner.comparingGroup()){
            filmstrip.setVisibility(on(FILMSTRIP)?View.VISIBLE:View.INVISIBLE);
            filmstrip=(View)filmstrip.getParent();
        }
        View actionBar=owner.findViewById(R.id.viewerActionBar);
        View bottom=owner.findViewById(R.id.viewerBottom);
        View stack=bottom.findViewById(R.id.viewerStackStrip);

        boolean wasActionBar=SlideChrome.visible(actionBar);
        boolean wasBottom=SlideChrome.visible(bottom);

        visibility(R.id.btnViewerPanel,browse);
        visibility(R.id.btnMoreViewer,browse);
        visibility(R.id.viewerInformation,info);
        visibility(R.id.viewerQuickRating,browse&&on(6));

        SlideChrome.vertical(owner.findViewById(R.id.viewerToolbar),visible,-1);
        SlideChrome.vertical(bottom,showBottom,1);
        visibility(R.id.btnPrev,bars&&on(ARROWS)&&browse);
        visibility(R.id.btnNext,bars&&on(ARROWS)&&browse);

        if(info&&wasBottom&&wasActionBar!=showActionBar){
            animateBottomStack(infoView,stack,filmstrip,actionBar,bottom,showActionBar,stripArea&&browse);
            return;
        }
        if(!showBottom||!wasBottom||!info){
            cancelBottomShift();
            settleStack(stack,showActionBar);
            infoView.setTranslationY(0f);
            filmstrip.setTranslationY(0f);
            actionBar.animate().cancel();
            actionBar.setTranslationY(0f);
            actionBar.setTag(R.id.chromeVisibility,showActionBar);
            actionBar.setVisibility(showActionBar?View.VISIBLE:View.GONE);
            filmstrip.setVisibility(showFilmstrip?View.VISIBLE:View.GONE);
            return;
        }
        if(bottomShiftAnimator==null){
            settleStack(stack,showActionBar);
            actionBar.setTag(R.id.chromeVisibility,showActionBar);
            actionBar.setVisibility(showActionBar?View.VISIBLE:View.GONE);
            filmstrip.setVisibility(showFilmstrip?View.VISIBLE:View.GONE);
            infoView.setTranslationY(0f);
            filmstrip.setTranslationY(0f);
            actionBar.setTranslationY(0f);
        }else if(showActionBar&&filmstrip.getVisibility()!=(showFilmstrip?View.VISIBLE:View.GONE)){
            filmstrip.setVisibility(showFilmstrip?View.VISIBLE:View.GONE);
            if(!showFilmstrip)filmstrip.setTranslationY(0f);
        }
    }

    private static void settleStack(View stack,boolean show){
        if(stack==null)return;
        stack.setTranslationY(0f);
        // Only ViewerStackStrip knows whether a group is loaded and eligible to appear.
        if(!show)stack.setVisibility(View.GONE);
    }

    private void animateBottomStack(View infoView,View stack,View filmstrip,View actionBar,View bottom,
                                    boolean showActionBar,boolean filmstripEnabled){
        float currentOffset=infoView.getTranslationY();
        boolean wasAnimating=bottomShiftAnimator!=null;
        cancelBottomShift();
        actionBar.animate().cancel();
        actionBar.setTag(R.id.chromeVisibility,showActionBar);

        if(!bottom.isAttachedToWindow()||!bottom.getRootView().isLaidOut()||!ValueAnimator.areAnimatorsEnabled()){
            settleStack(stack,showActionBar);
            infoView.setTranslationY(0f);
            filmstrip.setTranslationY(0f);
            actionBar.setTranslationY(0f);
            actionBar.setVisibility(showActionBar?View.VISIBLE:View.GONE);
            filmstrip.setVisibility(showActionBar&&filmstripEnabled?View.VISIBLE:View.GONE);
            return;
        }

        int actionH=actionBar.getHeight()>0?actionBar.getHeight():Ui.dp(owner,52);
        int filmH=filmstripEnabled?(filmstrip.getHeight()>0?filmstrip.getHeight():Ui.dp(owner,76)):0;
        int stackH=stack!=null&&stack.getVisibility()==View.VISIBLE
                ?(stack.getHeight()>0?stack.getHeight():Ui.dp(owner,64)):0;
        float delta=actionH+filmH+stackH;

        actionBar.setVisibility(View.VISIBLE);
        filmstrip.setVisibility(filmstripEnabled?View.VISIBLE:View.GONE);

        float startY;
        float endY;
        if(showActionBar){
            startY=wasAnimating?currentOffset:delta;
            endY=0f;
        }else{
            startY=wasAnimating?currentOffset:0f;
            endY=delta;
        }

        infoView.setTranslationY(startY);
        if(stack!=null)stack.setTranslationY(startY);
        if(filmstripEnabled)filmstrip.setTranslationY(startY);
        actionBar.setTranslationY(startY);

        ValueAnimator animator=ValueAnimator.ofFloat(startY,endY);
        animator.setDuration(showActionBar?220L:180L);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(anim->{
            float y=(Float)anim.getAnimatedValue();
            infoView.setTranslationY(y);
            if(stack!=null)stack.setTranslationY(y);
            if(filmstripEnabled)filmstrip.setTranslationY(y);
            actionBar.setTranslationY(y);
        });
        animator.addListener(new AnimatorListenerAdapter(){
            boolean cancelled;
            @Override public void onAnimationCancel(Animator animation){cancelled=true;}
            @Override public void onAnimationEnd(Animator animation){
                if(bottomShiftAnimator==animator)bottomShiftAnimator=null;
                infoView.setTranslationY(0f);
                filmstrip.setTranslationY(0f);
                actionBar.setTranslationY(0f);
                settleStack(stack,cancelled||showActionBar);
                if(cancelled)return;
                if(!showActionBar){
                    actionBar.setVisibility(View.GONE);
                    filmstrip.setVisibility(View.GONE);
                }
            }
        });
        bottomShiftAnimator=animator;
        animator.start();
    }
}
