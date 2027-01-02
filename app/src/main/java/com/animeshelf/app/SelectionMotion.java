package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.graphics.Outline;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/** The bar occupies the wider layout during a transition. Only render properties
 * change per frame. The system uses these same transforms for child hit testing. */
final class SelectionMotion extends ViewOutlineProvider {
    private final LinearLayout bar;
    private final int radius;
    private final ValueAnimator clock=ValueAnimator.ofFloat(0,1);
    private View online;
    private boolean expanded;
    private float progress,from,to;
    private int inset;
    int compactCell;

    SelectionMotion(LinearLayout bar,int radius){
        this.bar=bar;
        this.radius=radius;
        bar.setOutlineProvider(this);
        clock.addUpdateListener(frame->{
            float t=frame.getAnimatedFraction();
            progress=from+(to-from)*t;
            if(t>=1f)settle();
            else layout();
        });
    }

    void bind(View button){
        online=button;
        authorize(false);
    }

    void authorize(boolean allowed){
        if(online.isEnabled()==allowed)return;
        if(!allowed){
            online.cancelPendingInputEvents();
            online.setPressed(false);
        }
        online.setImportantForAccessibility(allowed?View.IMPORTANT_FOR_ACCESSIBILITY_YES:
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        online.setClickable(allowed);
        online.setEnabled(allowed);
    }

    void show(boolean show){
        authorize(show);
        if(expanded==show&&!clock.isStarted()&&progress==(show?1f:0f)
                &&online.getVisibility()==(show?View.VISIBLE:View.GONE))return;
        if(!bar.isLaidOut()||!bar.isShown()||!ValueAnimator.areAnimatorsEnabled()){
            expanded=show;
            finish();
            return;
        }
        if(expanded==show&&clock.isStarted())return;
        // Cancel without an end listener: a reversal starts at the last rendered fraction.
        clock.cancel();
        expanded=show;
        from=progress;
        to=show?1:0;
        if(from==to){settle();return;}
        if(show&&online.getVisibility()==View.GONE){
            online.setAlpha(0f);
            online.setVisibility(View.VISIBLE);
        }
        clock.setDuration(Math.max(1,Math.round(150*Math.abs(to-from))));
        // A cancelled animator can retain a seek fraction before its first vsync.
        // The old progress is already included in 'from'.
        clock.setCurrentFraction(0);
        clock.start();
    }

    void exit(){
        // SlideChrome owns the exit. Freeze this frame until the bar actually disappears.
        if(bar.isShown()&&(!SlideChrome.visible(bar)
                ||bar.getParent() instanceof View parent&&!SlideChrome.visible(parent))){
            clock.cancel();
            expanded=false;
        }else reset();
    }

    void reset(){
        authorize(false);
        if(!expanded&&!clock.isStarted()&&online.getVisibility()==View.GONE)return;
        expanded=false;
        finish();
    }

    void finish(){
        clock.cancel();
        if(online!=null)settle();
    }

    private void settle(){
        progress=expanded?1:0;
        online.setVisibility(expanded?View.VISIBLE:View.GONE);
        online.setAlpha(1);
        online.setScaleX(1);
        online.setScaleY(1);
        for(int i=0;i<bar.getChildCount();i++)bar.getChildAt(i).setTranslationX(0);
        clip(0);
    }

    void layout(){
        if(!clock.isStarted()||online.getVisibility()!=View.VISIBLE)return;
        // On very narrow screens the five remaining cells can grow back to 48dp.
        int gain=compactCell==0?0:Math.max(0,compactCell-online.getWidth());
        int visible=0;
        for(int i=0;i<bar.getChildCount();i++)
            if(bar.getChildAt(i).getVisibility()!=View.GONE)visible++;
        float half=(online.getWidth()-gain*(visible-1))*.5f;
        float rest=1-progress;
        float shift=half;
        int direction=bar.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL?-1:1;
        for(int i=0;i<bar.getChildCount();i++){
            View child=bar.getChildAt(i);
            if(child.getVisibility()==View.GONE)continue;
            if(child==online){
                child.setTranslationX(direction*(shift-child.getWidth()*.5f)*rest);
                shift-=child.getWidth();
            }else{
                child.setTranslationX(direction*(shift+gain*.5f)*rest);
                shift+=gain;
            }
        }
        online.setScaleX(progress);
        online.setScaleY(progress);
        online.setAlpha(Math.max(0,(progress-.2f)/.8f));
        clip(Math.max(0,Math.round(half*rest)));
    }

    private void clip(int px){
        if(inset==px)return;
        inset=px;
        bar.invalidateOutline();
    }

    @Override public void getOutline(View v,Outline outline){
        outline.setRoundRect(inset,0,v.getWidth()-inset,v.getHeight(),radius);
    }
}
