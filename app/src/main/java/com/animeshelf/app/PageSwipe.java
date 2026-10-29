package com.animeshelf.app;

/** Gesture decisions are independent of decoding and Android animation timing. */
public final class PageSwipe {
    public static int destination(float offset,float velocity,int width,boolean previous,boolean next,float minVelocity){
        if(width<=0)return 0;int direction;
        if(Math.abs(velocity)>=minVelocity&&Math.abs(offset)>8)direction=velocity<0?1:-1;
        else if(Math.abs(offset)>=width*.22f)direction=offset<0?1:-1;else return 0;
        return direction<0?previous?-1:0:next?1:0;
    }
}
