package com.animeshelf.app;
import android.view.*;
import android.widget.ImageView;

/** Animate only the image; grid hit targets and drag coordinates remain unchanged. */
public final class ThumbnailPress {
    public static void reset(ImageView image){image.animate().cancel();image.setScaleX(1);image.setScaleY(1);}
    public static void attach(View cell,ImageView image){
        final float[] down=new float[2];final boolean[] pressed={false};int slop=ViewConfiguration.get(cell.getContext()).getScaledTouchSlop();
        cell.setOnTouchListener((v,e)->{switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:down[0]=e.getX();down[1]=e.getY();pressed[0]=true;image.animate().cancel();image.animate().scaleX(.96f).scaleY(.96f).setDuration(85).start();break;
            case MotionEvent.ACTION_MOVE:if(pressed[0]&&(Math.abs(e.getX()-down[0])>slop||Math.abs(e.getY()-down[1])>slop)){pressed[0]=false;reset(image);}break;
            case MotionEvent.ACTION_UP:pressed[0]=false;image.animate().cancel();image.animate().scaleX(1).scaleY(1).setDuration(130).start();break;
            case MotionEvent.ACTION_CANCEL:pressed[0]=false;reset(image);break;
        }return false;});
        cell.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){public void onViewAttachedToWindow(View v){}public void onViewDetachedFromWindow(View v){pressed[0]=false;reset(image);}});
    }
}
