package com.animeshelf.app;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Debug;
import android.os.SystemClock;

import com.animeshelf.app.imagesearch.ImageSearchModel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.Consumer;

/** CPU inference on real, pinned weights. No network, media writes, index writes or labeled user samples. */
final class InferenceTrial {
    private InferenceTrial() {}

    static void run(Context context, File root, int limit, Consumer<String> log) throws Exception {
        if (!SyntheticLibrary.EXPECTED.equals(context.getPackageName())
                || (limit!=10 && limit!=100 && limit!=1000)) throw new IllegalArgumentException("Invalid trial");
        File parent=context.getExternalFilesDir(null);
        if(parent==null) throw new IOException("Cannot access isolated app files");
        // Use the existing app-owned files root. A child directory made by adb can have
        // UID 2000 even on emulated storage and be unreadable after a streamed install.
        if (Files.isSymbolicLink(parent.toPath())) throw new IOException("Invalid model directory");
        byte[] buffer=new byte[128*1024];
        for (var kind:ImageSearchModel.Kind.values()) {
            long start=SystemClock.elapsedRealtime();
            File file=kind.file(context);
            boolean reuse=file.isFile() && !Files.isSymbolicLink(file.toPath()) && file.length()==kind.bytes
                    && kind.sha.equals(StorageAccess.hash(context,Uri.fromFile(file),()->false,buffer));
            if (!reuse) {
                File fixture=new File(parent,kind==ImageSearchModel.Kind.DINO?"dinov2-small-q8.onnx":kind.filename);
                if (!fixture.isFile() || fixture.length()!=kind.bytes || Files.isSymbolicLink(fixture.toPath()))
                    throw new IOException("Invalid fixture "+fixture.getName()+" bytes="+fixture.length());
                if(!ImageSearchModel.install(context,kind,Uri.fromFile(fixture),()->false,n->{}))
                    throw new IOException("Could not install "+kind);
                if (!kind.sha.equals(StorageAccess.hash(context,Uri.fromFile(file),()->false,buffer)))
                    throw new IOException("Invalid installed file "+file.getName());
            }
            log.accept("model="+kind.name()+" reused="+reuse+" verifiedMs="+(SystemClock.elapsedRealtime()-start));
        }
        PerformanceBudget.bind(context);
        ImageSearchModel.releaseIdle();
        try (var batch=PerformanceBudget.batch(context); var model=new ImageSearchModel(context,true)) {
            byte[][] known=new byte[48][];
            var digest=MessageDigest.getInstance("SHA-256");
            long[] encode=new long[limit];
            long totalRead=0, totalEncode=0;
            long alloc=stat("art.gc.bytes-allocated"), collections=stat("art.gc.gc-count");
            long start=SystemClock.elapsedRealtimeNanos();
            for(int i=0;i<limit;i++){
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                long mark=SystemClock.elapsedRealtimeNanos();
                File dir=new File(root,"set-"+(i/100)),path=new File(dir,"pic-"+(i+1)+".jpg");
                if (Files.isSymbolicLink(dir.toPath()) || Files.isSymbolicLink(path.toPath())
                        || !path.isFile() || path.length()>1_000_000) throw new IOException("Unexpected sample");
                var image=BitmapFactory.decodeFile(path.getAbsolutePath());
                if (image==null) throw new IOException("Decode failed");
                try {
                    if(image.getWidth()!=192 || image.getHeight()!=256) throw new IOException("Invalid sample size");
                    long decoded=SystemClock.elapsedRealtimeNanos();
                    totalRead+=decoded-mark;
                    var vectors=model.encode(image,false);
                    encode[i]=SystemClock.elapsedRealtimeNanos()-decoded;
                    totalEncode+=encode[i];
                    byte[] d=vectors.dino(), s=vectors.sscd();
                    if (d.length!=ImageSearchModel.BLOCKS*ImageSearchIndex.DINO_DIMS
                            || s.length!=ImageSearchIndex.SSCD_DIMS
                            || VectorSimd.dotInt8Java(d,0,d,0,ImageSearchIndex.DINO_DIMS)<=0
                            || VectorSimd.dotInt8Java(s,0,s,0,s.length)<=0)
                        throw new AssertionError("Missing features at row "+(i+1));
                    digest.update(d);
                    byte[] hash=digest.digest(s);
                    if(known[i%48]==null) known[i%48]=hash;
                    else if (!Arrays.equals(known[i%48],hash)) throw new AssertionError("Repeated sample mismatch at row "+(i+1));
                } finally { image.recycle(); }
                int n=i+1;
                if(n==10 || n==100 || n%250==0){
                    long elapsed=SystemClock.elapsedRealtimeNanos()-start;
                    long[] sorted=Arrays.copyOf(encode,n);
                    Arrays.sort(sorted);
                    log.accept("inference n="+n+" elapsedMs="+elapsed/1000000+" readMs="+totalRead/1000000
                            +" encodeMs="+totalEncode/1000000+" firstUs="+encode[0]/1000
                            +" p50Us="+sorted[(n-1)/2]/1000+" p95Us="+sorted[(95*n-1)/100]/1000
                            +" artBytes="+(stat("art.gc.bytes-allocated")-alloc)+" collections="+(stat("art.gc.gc-count")-collections)
                            +" samplePssKiB="+Debug.getPss());
                }
            }
            for (byte[] entry : known) if(entry!=null) digest.update(entry);
            log.accept("inference digest="+StorageAccess.hex(digest.digest()));
            // Same sessions and thread count, original foreground tensor handling. Excluded from timings.
            try (var reference=new ImageSearchModel(context)) {
                int checks=Math.min(limit,48);
                for (int i=0;i<checks;i++){
                    var file=new File(root,"set-0/pic-"+(i+1)+".jpg");
                    var image=BitmapFactory.decodeFile(file.getAbsolutePath());
                    if(image==null) throw new IOException("Reference decode failed");
                    try {
                        var output=reference.encode(image,false);
                        digest.update(output.dino());
                        if(!Arrays.equals(known[i],digest.digest(output.sscd())))
                            throw new AssertionError("Foreground vector differs at row "+(i+1));
                        if(i==0){
                            var a=model.encode(image,true);
                            var b=reference.encode(image,true);
                            if(!Arrays.equals(a.dino(),b.dino()) || !Arrays.equals(a.sscd(),b.sscd()))
                                throw new AssertionError("Region features differ");
                        }
                    } finally {image.recycle();}
                }
                log.accept("inference reference="+checks+" regions=OK");
                if(limit==100)compare(root,model,reference,log);
            }
        } finally { ImageSearchModel.releaseIdle(); }
    }

    /** Same process, warmed sessions, same inputs, alternating order. Keep disk I/O outside the window. */
    private static void compare(File root,ImageSearchModel batch,ImageSearchModel normal,
                                Consumer<String> log) throws Exception {
        var images=new android.graphics.Bitmap[8];
        try {
            for (int i=0;i<images.length;i++) {
                images[i]=BitmapFactory.decodeFile(new File(root,"set-0/pic-"+(i+1)+".jpg").getAbsolutePath());
                if(images[i]==null)throw new IOException("Comparison input");
            }
            var digest=MessageDigest.getInstance("SHA-256");
            byte[] expected=null;
            for (int round=0;round<6;round++) for(int turn=0;turn<2;turn++) {
                boolean original=((round+turn)&1)==0;
                var encoder=original?normal:batch;
                long allocated=stat("art.gc.bytes-allocated"), collections=stat("art.gc.gc-count");
                long start=SystemClock.elapsedRealtimeNanos();
                for(var image:images) {
                    var row=encoder.encode(image,false);
                    digest.update(row.dino());
                    digest.update(row.sscd());
                }
                long elapsed=SystemClock.elapsedRealtimeNanos()-start;
                long bytes=stat("art.gc.bytes-allocated")-allocated;
                long gc=stat("art.gc.gc-count")-collections;
                byte[] next=digest.digest();
                if(expected==null) expected=next;
                if(!Arrays.equals(next,expected))throw new AssertionError("Different outputs in interleaved trial");
                log.accept("binding round="+round+" mode="+(original?"original":"reused")
                        +" n="+images.length+" us="+elapsed/1000+" bytes="+bytes+" gc="+gc);
            }
        } finally {
            for(var image:images) if(image!=null) image.recycle();
        }
    }

    private static long stat(String key) {
        String v=Debug.getRuntimeStat(key);
        return v==null?0:Long.parseLong(v);
    }
}
