package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import java.io.*;
import java.util.*;

/** Proposals only. Never used as authority by the file queue. */
final class FrameReview {
    static final int EDGE=192, MAX_IMAGES=12;
    record Sample(long id,int width,int height,int[] pixels,int quantization,double detail){
        long area(){return (long)width*height;}
    }
    record Pair(long keep,long donor,String reason){}
    static Sample sample(FileOperations files,Models.MediaItem item)throws Exception{
        if(Math.min(item.width,item.height)<EDGE||Math.max(item.width,item.height)>32768)return null;
        StorageAccess.Ref ref=files.directories.get(files.storage.directory(item)).named(item.name);
        int quant;
        try(InputStream in=files.input(ref)){
            quant=header(in);
            if(quant<0)return null;
        }
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        try(InputStream in=files.input(ref)){BitmapFactory.decodeStream(in,null,options);}
        if(options.outWidth!=item.width||options.outHeight!=item.height)return null;
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        while(Math.max(item.width,item.height)/options.inSampleSize>768)options.inSampleSize*=2;
        Bitmap bitmap;
        try(InputStream in=files.input(ref)){bitmap=BitmapFactory.decodeStream(in,null,options);}
        if(bitmap==null)return null;
        try{
            if(bitmap.hasAlpha()||Math.min(bitmap.getWidth(),bitmap.getHeight())<EDGE)return null;
            Bitmap scaled=Bitmap.createScaledBitmap(bitmap,EDGE,EDGE,true);
            try{
                int[] data=new int[EDGE*EDGE];
                scaled.getPixels(data,0,EDGE,0,0,EDGE,EDGE);
                return new Sample(item.id,item.width,item.height,data,quant,edgeDetail(bitmap));
            }finally{if(scaled!=bitmap)scaled.recycle();}
        }finally{bitmap.recycle();}
    }

    // Restrict suggestions to opaque static RGB PNG and ordinary JPEG. Inspect headers, not suffixes.
    private static int header(InputStream in)throws IOException{
        byte[] buf=new byte[65536];int len=0;
        while(len<buf.length){
            int n=in.read(buf,len,buf.length-len);
            if(n<=0)break;
            len+=n;
        }
        if(len<32)return -1;
        if((buf[0]&255)==137&&buf[1]=='P'&&buf[2]=='N'&&buf[3]=='G'&&buf[25]==2){
            for(int p=8;p+8<len;){
                long size=0;
                for(int k=0;k<4;k++)size=size*256+(buf[p+k]&255);
                String chunk=new String(buf,p+4,4,java.nio.charset.StandardCharsets.US_ASCII);
                if(chunk.equals("IDAT"))return 0;
                if(chunk.equals("acTL")||chunk.equals("tRNS")||chunk.equals("iCCP")||size>len)return -1;
                p+=12+(int)size;
            }
            return -1;
        }
        if((buf[0]&255)!=255||(buf[1]&255)!=216)return -1;
        for(int p=2;p+4<len&&(buf[p]&255)==255;){
            int marker=buf[p+1]&255;
            int size=((buf[p+2]&255)<<8)|(buf[p+3]&255);
            if(size<2||p+size+2>len||marker==218)return -1;
            if(marker==219&&size>=67&&buf[p+4]==0){
                int total=0;
                for(int i=0;i<64;i++)total+=buf[p+5+i]&255;
                return total;
            }
            p+=size+2;
        }
        return -1;
    }
    // Detect severe smoothing introduced by simple interpolation. This is a veto,
    // never a score that can independently decide which file to discard.
    private static double edgeDetail(Bitmap image){
        int width=image.getWidth();int[] row=new int[width];
        long gradient=0,curvature=0;
        for(int y=0;y<image.getHeight();y+=2){
            image.getPixels(row,0,width,0,y,width,1);
            int previous=0;
            for(int x=1;x<width;x++){
                int d=Color.green(row[x])-Color.green(row[x-1]);
                if(Math.abs(d)>8||Math.abs(previous)>8){
                    curvature+=(long)(d-previous)*(d-previous);
                    gradient+=(long)d*d;
                }
                previous=d;
            }
        }
        return gradient==0?0:(double)curvature/gradient;
    }
    static Pair compare(Sample a,Sample b){
        if(Math.abs((double)a.width*b.height/((double)b.width*a.height)-1)>.004)return null;
        Sample high=a.area()>=b.area()?a:b,low=high==a?b:a;
        if(high.area()>low.area()*9L)return null;
        long sum=0,detail=0;
        int[] local=new int[24*24];
        // A faint watermark in a flat area can be invisible in the mean image error.
        int[] energyA=new int[local.length],energyB=new int[local.length];
        for(int i=0;i<a.pixels.length;i++){
            int x=a.pixels[i],y=b.pixels[i];
            int error=Math.max(Math.abs(Color.red(x)-Color.red(y)),
                    Math.max(Math.abs(Color.green(x)-Color.green(y)),Math.abs(Color.blue(x)-Color.blue(y))));
            if(error>56)return null;
            sum+=error;
            int block=i/EDGE/8*24+i%EDGE/8;
            if((local[block]+=error)>64*14)return null;
            for(int step=1;step<=EDGE;step*=EDGE){
                if(step==1?i%8==0:i/EDGE%8==0)continue;
                int da=Color.green(x)-Color.green(a.pixels[i-step]);
                int db=Color.green(y)-Color.green(b.pixels[i-step]);
                energyA[block]+=da*da;energyB[block]+=db*db;
                if(step==1)detail+=Math.abs(da);
            }
        }
        if(sum>4L*EDGE*EDGE||detail<EDGE*EDGE)return null;
        for(int i=0;i<local.length;i++){
            int lo=Math.min(energyA[i],energyB[i]),hi=Math.max(energyA[i],energyB[i]);
            if(lo<120 && hi>800 && local[i]>110)return null;
        }
        if(high.area()==low.area()){
            if(a.quantization<=0||b.quantization<=0||Math.abs(a.quantization-b.quantization)<300)return null;
            high=a.quantization<b.quantization?a:b;
            low=high==a?b:a;
            return new Pair(high.id,low.id,"相同尺寸，JPEG 亮度量化更细");
        }
        if(high.detail<=0||low.detail<=0||high.detail<low.detail*.67||high.detail>low.detail*2.3)return null;
        if(high.area()<low.area()*1.44||high.quantization>0&&low.quantization>0&&high.quantization>low.quantization+128)return null;
        return new Pair(high.id,low.id,"构图与局部接近，推荐分辨率更高者（可能是放大图）");
    }
    // No transitive closure. Multiple possible higher-resolution sources are ambiguous.
    static List<Pair> suggestions(List<Sample> images){
        if(images.size()>MAX_IMAGES)return List.of();
        Map<Long,List<Pair>> incoming=new LinkedHashMap<>();
        for(int i=0;i<images.size();i++)for(int j=0;j<i;j++){
            Pair p=compare(images.get(i),images.get(j));
            if(p!=null)incoming.computeIfAbsent(p.donor,k->new ArrayList<>()).add(p);
        }
        List<Pair> result=new ArrayList<>();
        for(var edges:incoming.values())if(edges.size()==1&&!incoming.containsKey(edges.get(0).keep))result.add(edges.get(0));
        return result;
    }
}
