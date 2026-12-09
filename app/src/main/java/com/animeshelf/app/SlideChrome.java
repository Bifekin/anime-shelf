package com.animeshelf.app;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

public final class SlideChrome {
    static boolean visible(View view){
        Boolean target=(Boolean)view.getTag(R.id.chromeVisibility);
        return target==null?view.getVisibility()==View.VISIBLE:target;
    }
    public static void vertical(View view,boolean show,int direction){
        Boolean previous=(Boolean)view.getTag(R.id.chromeVisibility);
        if(previous!=null&&previous==show)return;
        view.setTag(R.id.chromeVisibility,show);
        view.animate().cancel();
        int visibility=show?View.VISIBLE:View.GONE;
        if(!view.isAttachedToWindow()||!view.getRootView().isLaidOut()||!ValueAnimator.areAnimatorsEnabled()){
            view.setTranslationY(0);view.setVisibility(visibility);return;
        }
        float distance=direction*Math.max(view.getHeight(),Ui.dp(view.getContext(),48));
        if(show&&view.getVisibility()!=View.VISIBLE){
            view.setTranslationY(distance);view.setVisibility(View.VISIBLE);
        }else if(!show&&view.getVisibility()!=View.VISIBLE)return;
        view.animate().translationY(show?0:distance).setDuration(show?220:165)
                .setInterpolator(new DecelerateInterpolator()).withEndAction(()->{
                    if(!show){view.setVisibility(View.GONE);view.setTranslationY(0);}
                }).start();
    }
    private SlideChrome(){}
}
