package com.animeshelf.app.imagesearch;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import com.animeshelf.app.AutoTagRank;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.StorageAccess;
import com.animeshelf.app.VisualFingerprint;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Pinned CPU encoders. DINO whole/region descriptors share one inference. */
public final class ImageSearchModel implements AutoCloseable {
    public static final int DIMS = ImageSearchIndex.DINO_DIMS, BLOCKS = 6;
    private static final int EDGE = 224, PATCHES = 16;
    private static final String DINO_URL = "https://huggingface.co/Xenova/dinov2-small/resolve/"
            +"c2bb04a51fab207c420665f1946016107bffc701/onnx/model_quantized.onnx";
    private static final float[] MEAN = {.485f,.456f,.406f}, STD = {.229f,.224f,.225f};
    private static final long IDLE_RELEASE_MS = 60_000L;
    private static final Object runtimeLock = new Object();
    private static final java.util.concurrent.ScheduledExecutorService IDLE_REAPER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ImageSearchModel-Reaper");
                t.setDaemon(true);
                return t;
            });
    private static java.util.concurrent.ScheduledFuture<?> pendingRelease;
    private static OrtEnvironment environment;
    private static OrtSession dino, sscd;
    private static int users;
    private final Context app;

    public enum Kind {
        SSCD("SSCD","sscd-mixup-224.onnx",98146620,"9e05731228993b47935908d63a22c87bdd12eb753a5b71e1a11cae525fc689f4"),
        DINO("DINOv2","dinov2-small-q8-3afdc8bc.onnx",24451943,"3afdc8bc63b50558d6e5770f5b799bb82455c2311183a2de43803f343a29d917");

        public final String label, filename, sha;
        public final long bytes;

        Kind(String label,String filename,long bytes,String sha) {
            this.label=label;
            this.filename=filename;
            this.bytes=bytes;
            this.sha=sha;
        }

        public File file(Context context) { return new File(context.getNoBackupFilesDir(),filename); }

        public boolean installed(Context context) { return file(context).length()==bytes; }
    }

    public record Vectors(byte[] dino, byte[] sscd) {}

    public ImageSearchModel(Context context) {
        app=context.getApplicationContext();
        synchronized (runtimeLock) {
            users++;
            if (pendingRelease != null) {
                pendingRelease.cancel(false);
                pendingRelease = null;
            }
        }
    }

    public static Kind missing(Context context) {
        if (!Kind.SSCD.installed(context)) return Kind.SSCD;
        if (!Kind.DINO.installed(context)) return Kind.DINO;
        return null;
    }

    public static boolean install(Context context, Kind model, Uri importUri, BooleanSupplier stop, IntConsumer progress) throws Exception {
        if (model.installed(context)) return true;
        File destination=model.file(context);
        if (importUri != null) {
            try (InputStream input = context.getContentResolver().openInputStream(importUri)) {
                return copy(input,destination,model,stop,progress);
            }
        }
        if (model!=Kind.DINO) throw new IOException("请导入 "+model.filename);
        HttpURLConnection connection=(HttpURLConnection)new URL(DINO_URL).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        try (InputStream input = connection.getInputStream()) {
            return copy(input,destination,model,stop,progress);
        } finally { connection.disconnect(); }
    }

    private static boolean copy(InputStream input, File destination, Kind model,
                                BooleanSupplier stop, IntConsumer progress) throws Exception {
        if (input == null) throw new IOException("无法读取 "+model.label+" 模型");
        File partial = new File(destination.getPath()+".part");
        try {
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            int last=-1;
            long bytes=0;
            byte[] buffer=new byte[128*1024];
            try (FileOutputStream output=new FileOutputStream(partial)) {
                for (int count; (count=input.read(buffer))!=-1;) {
                    if (stop.getAsBoolean()) return false;
                    bytes+=count;
                    if (bytes>model.bytes) throw new IOException(model.label+" 模型文件大小不符");
                    output.write(buffer,0,count);
                    sha.update(buffer,0,count);
                    int percent=(int)(100*bytes/model.bytes);
                    if (percent!=last) { progress.accept(percent); last=percent; }
                }
            }
            if (stop.getAsBoolean()) return false;
            if (bytes!=model.bytes || !model.sha.equals(StorageAccess.hex(sha.digest())))
                throw new IOException(model.label+" 模型校验失败");
            return partial.renameTo(destination);
        } finally { if (partial.exists()) partial.delete(); }
    }

    private OrtSession session(boolean copyModel) throws Exception {
        if (environment == null) environment=OrtEnvironment.getEnvironment();
        if (!copyModel && dino != null) return dino;
        if (copyModel && sscd != null) return sscd;
        File path=(copyModel?Kind.SSCD:Kind.DINO).file(app);
        try (OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            OrtSession session=environment.createSession(path.getAbsolutePath(),options);
            if (copyModel) sscd=session; else dino=session;
            return session;
        }
    }

    public Vectors encode(Bitmap bitmap, boolean extraCopyRegions) throws Exception {
        Kind missing=missing(app);
        if (missing!=null) throw new IOException("请先准备 "+missing.label+" 模型");
        synchronized (runtimeLock) {
            Bitmap input=Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas=new Canvas(input);
                Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
                float ratio=EDGE/(float)Math.max(bitmap.getWidth(),bitmap.getHeight());
                float w=bitmap.getWidth()*ratio,h=bitmap.getHeight()*ratio;
                RectF fit=new RectF((EDGE-w)/2,(EDGE-h)/2,(EDGE+w)/2,(EDGE+h)/2);
                canvas.drawColor(Color.WHITE);
                canvas.drawBitmap(bitmap,null,fit,paint);
                byte[] semantic=dinoTokens((float[][][])infer(session(false),input,"last_hidden_state"),fit);
                OrtSession copies=session(true);
                int[][] regions=VisualFingerprint.REGIONS;
                int blocks=extraCopyRegions?regions.length:1;
                int dimensions=ImageSearchIndex.SSCD_DIMS;
                byte[] copy=new byte[blocks*dimensions];
                for (int i=0;i<blocks;i++) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    int[] r=regions[i];
                    int bw=bitmap.getWidth(), bh=bitmap.getHeight();
                    Rect area=new Rect(r[0]*bw/12,r[1]*bh/12,Math.max(r[0]*bw/12+1,r[2]*bw/12),
                            Math.max(r[1]*bh/12+1,r[3]*bh/12));
                    canvas.drawColor(Color.WHITE);
                    canvas.drawBitmap(bitmap,area,new RectF(0,0,EDGE,EDGE),paint);
                    byte[] vector=AutoTagRank.quantize(((float[][])infer(copies,input,"image_embeds"))[0]);
                    System.arraycopy(vector,0,copy,i*dimensions,dimensions);
                }
                return new Vectors(semantic,copy);
            } finally { input.recycle(); }
        }
    }

    private static Object infer(OrtSession session, Bitmap bitmap, String name) throws OrtException {
        int size=EDGE*EDGE;
        int[] rgb=new int[size];
        float[] values=new float[3*size];
        bitmap.getPixels(rgb,0,EDGE,0,0,EDGE,EDGE);
        for (int c=0;c<3;c++) for (int i=0;i<size;i++)
            values[c*size+i]=((rgb[i] >>> (16-8*c) & 255)/255f-MEAN[c])/STD[c];
        try (OnnxTensor tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(values),new long[]{1,3,EDGE,EDGE});
             OrtSession.Result result=session.run(Collections.singletonMap("pixel_values",tensor),Collections.singleton(name))) {
            return result.get(0).getValue();
        }
    }

    public static byte[] dinoTokens(float[][][] output, RectF fit) throws IOException {
        if (output.length!=1 || output[0].length!=1+PATCHES*PATCHES || output[0][0].length!=DIMS)
            throw new IOException("DINOv2 输出尺寸不符");
        byte[] result=new byte[BLOCKS*DIMS];
        System.arraycopy(AutoTagRank.quantizeUnit(output[0][0]),0,result,0,DIMS);
        for (int region=1;region<BLOCKS;region++) {
            int[] box=VisualFingerprint.REGIONS[region==1?0:region];
            float[] pooled=new float[DIMS];
            int count=0;
            for (int y=0;y<PATCHES;y++) for (int x=0;x<PATCHES;x++) {
                float px=(x+.5f)*14, py=(y+.5f)*14;
                float rx=(px-fit.left)*12/fit.width(), ry=(py-fit.top)*12/fit.height();
                if (rx<box[0] || rx>=box[2] || ry<box[1] || ry>=box[3]) continue;
                float[] token=output[0][1+y*PATCHES+x];
                for (int k=0;k<DIMS;k++) pooled[k]+=token[k];
                count++;
            }
            if (count>0) System.arraycopy(AutoTagRank.quantizeUnit(pooled),0,result,region*DIMS,DIMS);
        }
        return result;
    }

    public static void releaseIdle() {
        synchronized (runtimeLock) {
            if (pendingRelease != null) {
                pendingRelease.cancel(false);
                pendingRelease = null;
            }
            if (users != 0) return;
            closeSessionsLocked();
        }
    }

    private static void closeSessionsLocked() {
        try { if (dino != null) dino.close(); } catch (Exception ignored) {}
        finally {
            dino = null;
            try { if (sscd != null) sscd.close(); } catch (Exception ignored) {}
            finally { sscd = null; }
        }
    }

    @Override public void close() {
        synchronized (runtimeLock) {
            if (--users > 0) return;
            users = 0;
            if (pendingRelease != null) pendingRelease.cancel(false);
            pendingRelease = IDLE_REAPER.schedule(() -> {
                synchronized (runtimeLock) {
                    if (users == 0) closeSessionsLocked();
                    pendingRelease = null;
                }
            }, IDLE_RELEASE_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }
}
