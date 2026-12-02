package com.animeshelf.app;

import android.graphics.Bitmap;
import java.util.Arrays;

/** Haruka's white letterbox, bicubic RGB resize and ImageNet normalization. */
final class HarukaInput {
    static final float[] RED=normalized(.485f,.229f),GREEN=normalized(.456f,.224f),BLUE=normalized(.406f,.225f);
    private static float[] normalized(float mean,float sd){
        float[] out=new float[256];for(int i=0;i<out.length;i++)out[i]=(i/255f-mean)/sd;return out;
    }
    static byte score(float logit){return (byte)Math.round(255/(1+Math.exp(-logit)));}

    static void resize(Bitmap image,int[] target,int edge){
        int w=image.getWidth(),h=image.getHeight();
        float scale=(float)edge/Math.max(w,h);
        int nw=w>=h?edge:Math.max(1,(int)(w*scale)),nh=h>=w?edge:Math.max(1,(int)(h*scale));
        int x0=(edge-nw)/2,y0=(edge-nh)/2;
        int[] source=new int[w*h];image.getPixels(source,0,w,0,0,w,h);
        for(int i=0;i<source.length;i++)source[i]=opaque(source[i]);
        int[] horizontal=w==nw?source:new int[h*nw];
        if(w!=nw){
            Filter[] x=filters(w,nw);
            for(int y=0;y<h;y++)for(int j=0;j<nw;j++)horizontal[y*nw+j]=blend(source,y*w,1,x[j]);
        }
        Arrays.fill(target,0xffffffff);
        if(h==nh){
            for(int y=0;y<nh;y++)System.arraycopy(horizontal,y*nw,target,(y+y0)*edge+x0,nw);
        }else{
            Filter[] y=filters(h,nh);
            for(int i=0;i<nh;i++)for(int x=0;x<nw;x++)target[(i+y0)*edge+x+x0]=blend(horizontal,x,nw,y[i]);
        }
    }
    private static int opaque(int color){
        int a=color>>>24;if(a==255)return color;
        int white=(255-a)*255+127;
        return rgb((((color>>16)&255)*a+white)/255,(((color>>8)&255)*a+white)/255,((color&255)*a+white)/255);
    }
    private record Filter(int start,float[] weights) {}
    private static Filter[] filters(int in,int out){
        Filter[] result=new Filter[out];
        double scale=(double)in/out,support=Math.max(1,scale);
        for(int i=0;i<out;i++){
            double center=(i+.5)*scale-.5;
            int first=Math.max(0,(int)Math.ceil(center-2*support)),last=Math.min(in-1,(int)Math.floor(center+2*support));
            float[] weights=new float[last-first+1];float sum=0;
            for(int j=first;j<=last;j++){
                double d=Math.abs(j-center)/support;
                float value=(float)(d<1?((1.5*d-2.5)*d)*d+1:d<2?((-.5*d+2.5)*d-4)*d+2:0);
                weights[j-first]=value;sum+=value;
            }
            for(int j=0;j<weights.length;j++)weights[j]/=sum;
            result[i]=new Filter(first,weights);
        }
        return result;
    }
    private static int blend(int[] pixels,int offset,int stride,Filter filter){
        int at=offset+stride*filter.start();float r=0,g=0,b=0;
        for(float weight:filter.weights()){
            int color=pixels[at];at+=stride;r+=weight*((color>>16)&255);g+=weight*((color>>8)&255);b+=weight*(color&255);
        }
        return rgb(clamp(r),clamp(g),clamp(b));
    }
    private static int clamp(float v){return Math.min(255,Math.max(0,Math.round(v)));}
    private static int rgb(int r,int g,int b){return 0xff000000|r<<16|g<<8|b;}
}
