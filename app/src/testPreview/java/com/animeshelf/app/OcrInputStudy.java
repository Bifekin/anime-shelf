package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Debug;
import android.os.SystemClock;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Device-only paired input probe. A private, temporary image is generated from scratch
 * for each pair. No external media, OCR cache, recognized text or identifiers in output.
 * Call from the instrumentation thread in a separate non-distributable test APK.
 */
final class OcrInputStudy {
    private static final String[] GROUPS = {"document", "screen", "mark", "dialogue", "negative"};
    private static int group(int i) { return i<15 ? 0 : i<25 ? 1 : i<40 ? 2 : i<50 ? 3 : 4; }
    private static boolean japanese(int i) { return i>=45 && i<50; }
    private static boolean turned(int i) { return i%4==1; }

    private static String target(int i) {
        return switch (group(i)) {
            case 0 -> "00" + (100000 + i * 811);
            case 1 -> "K" + (110000 + i * 81);
            case 2 -> i%2==0 ? "@Mio_" + (100+i) : "00" + (100000 + i * 17);
            case 3 -> japanese(i) ? "雨がやんだら" : "风吹过山野";
            default -> "";
        };
    }

    private static void create(File file, int i) throws IOException {
        int w = switch(i%5) { case 0 -> 2100; case 1 -> 2560; case 2 -> 4096;
            case 3 -> 3200; default -> 1080; };
        int h = w==1080 ? 4500 : (w==2100 ? 1200 : w/2);
        Bitmap picture = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(picture);
            if (turned(i)) c.rotate(180, w/2f,h/2f);
            c.drawColor(0xfff5f7fa);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xffcedbe7);
            c.drawRect(0,0,w, h*.11f,p);
            int g = group(i);
            if (g < 2) {
                p.setTextSize(38);
                p.setColor(0xff223550);
                c.drawText(g==0?"示例凭证  SAMPLE":"离线任务清单",60,86,p);
                p.setStrokeWidth(2);
                p.setColor(0xffb6c5d5);
                for (int n=1;n<=4;n++) c.drawLine(40,h*.25f+96*n,w-40,h*.25f+96*n,p);
                p.setTextSize(28);
                p.setColor(0xff465469);
                c.drawText(g==0?"编号":"记录",64,h*.25f+164,p);
                c.drawText("2026-01-01",64,h*.25f+256,p);
            } else if (g==4 && i>=54) {
                p.setColor(0xff768aa0);
                for (int n=0;n<16;n++) c.drawCircle(w*.2f+n*26,h*.33f+(n%3)*17,9,p);
                if (i>=58) {
                    p.setTextSize(44);
                    c.drawText("2026-01-01",64,h*.52f,p);
                }
            }
            if (g<4) {
                p.setColor(g==2 && i%3==0 ? 0xffbcc4cc : 0xff182434);
                p.setTextSize(18 + 6*(i%4));
                String word = target(i);
                if (i>=48) {
                    for (int j=0;j<word.length();j++)
                        c.drawText(word,j,j+1,w*.7f,h*.25f+j*(p.getTextSize()+4),p);
                } else {
                    float x = g==2 ? w-26-p.measureText(word) : w*.42f;
                    float y = g==2 ? h-26 : h*.25f+164;
                    c.drawText(word,x,y,p);
                }
            }
            try (var out = new FileOutputStream(file)) {
                if (!picture.compress(Bitmap.CompressFormat.JPEG,96,out)) throw new IOException("fixture");
            }
        } finally { picture.recycle(); }
        if (turned(i)) {
            var exif = new ExifInterface(file);
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, "3");
            exif.saveAttributes();
        }
    }

    private record Result(boolean correct, boolean any, int width, int height, long decode, long infer) {}
    private static Result infer(OcrEngine engine,File input,int i,String mode) throws IOException {
        long begin=SystemClock.elapsedRealtime();
        try (var stream = new FileInputStream(input)) {
            var frame=OcrDecodeTrial.decode(stream, (RectF)null,mode);
            try {
                long decoded=SystemClock.elapsedRealtime();
                var result=engine.read(frame.bitmap,japanese(i));
                long finish=SystemClock.elapsedRealtime();
                boolean matched=false;
                for (var line:result) {
                    String value=line.text().trim();
                    if (group(i)==3 ? value.contains(target(i)) : Arrays.asList(value.split("\\s+")).contains(target(i)))
                        matched=true;
                }
                return new Result(matched,!result.isEmpty(),frame.bitmap.getWidth(),frame.bitmap.getHeight(),
                        decoded-begin,finish-decoded);
            } finally { frame.recycle(); }
        }
    }

    static void run(Context context,Consumer<String> report) throws Exception {
        if (!"com.animeshelf.app.preview.trial".equals(context.getPackageName())) throw new IllegalStateException();
        var engine=new OcrEngine(context);
        File file=File.createTempFile("paired-", ".jpg",context.getCacheDir());
        try {
            int[][] counts=new int[5][7];
            int cPairs=0,cWins=0,cLosses=0,cChanged=0;
            long first=SystemClock.elapsedRealtime();
            int peak=0;
            create(file,0);
            for (int n=0;n<5;n++) infer(engine,file,0,"A");
            for(int i=0;i<60;i++) {
                create(file,i);
                boolean reverse=(i&1)!=0;
                Result left=infer(engine,file,i,reverse?"B":"A");
                Result right=infer(engine,file,i,reverse?"A":"B");
                Result a=reverse?right:left,b=reverse?left:right;
                int[] group=counts[group(i)];
                group[0]++;
                if(a.correct)group[1]++;
                if(b.correct)group[2]++;
                if(!a.correct&&b.correct)group[3]++;
                if(a.correct&&!b.correct)group[4]++;
                if(a.any)group[5]++;
                if(b.any)group[6]++;
                String extra="";
                if(turned(i)) {
                    Result c=infer(engine,file,i,"C");
                    cPairs++;
                    if (a.width!=c.width||a.height!=c.height)cChanged++;
                    if(!a.correct&&c.correct)cWins++;
                    if(a.correct&&!c.correct)cLosses++;
                    extra=" c="+stats(c);
                }
                if (i%5==4) peak=Math.max(peak,(int)Debug.getPss());
                report.accept("pair="+i+" a="+stats(a)+" b="+stats(b)+extra);
            }
            for (int i=0;i<counts.length;i++) report.accept("group="+GROUPS[i]+" "+Arrays.toString(counts[i]));
            report.accept("C pairs="+cPairs+" changed="+cChanged+" wins="+cWins+" losses="+cLosses+
                    " sampledPssKiB="+peak+" wallMs="+(SystemClock.elapsedRealtime()-first));
        } finally {
            engine.close();
            if(file.exists()&&!file.delete()) throw new IOException("fixture cleanup");
        }
    }

    private static String stats(Result result) {
        return result.width+"x"+result.height+","+result.decode+","+result.infer+","+(result.correct?1:0);
    }
}
