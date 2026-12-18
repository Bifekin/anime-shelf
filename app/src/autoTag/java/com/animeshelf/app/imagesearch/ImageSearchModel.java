package com.animeshelf.app.imagesearch;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.PowerManager;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.ModelFiles;
import com.animeshelf.app.VisualFingerprint;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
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
    private static int users,backgroundUsers,runtimeThreads;
    private static long nextPolicyCheck;
    private final Context app;
    private final boolean backgroundBatch;
    private Bitmap scratchBitmap;
    private Canvas scratchCanvas;
    private Paint scratchPaint;
    private final RectF scratchFit = new RectF();
    private final RectF scratchDest = new RectF(0, 0, EDGE, EDGE);
    private final Rect scratchSrc = new Rect();
    private int[] scratchPixels;
    private float[] scratchTensor;
    private float[] scratchPooled;
    private BatchBuffers batchBuffers;
    private boolean legacyOutput;
    private boolean closed;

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
        this(context, false);
    }

    public ImageSearchModel(Context context, boolean backgroundBatch) {
        app=context.getApplicationContext();
        this.backgroundBatch=backgroundBatch;
        synchronized (runtimeLock) {
            users++;
            if (backgroundBatch) backgroundUsers++;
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
        if (importUri==null && model.installed(context)) return true;
        boolean ready=ModelFiles.install(context,model.file(context),model.bytes,model.sha,
                model==Kind.DINO?DINO_URL:null,importUri,false,stop,progress);
        if (ready) {
            // encode() holds the same lock. Never close an ONNX session during an active run.
            synchronized (runtimeLock) { closeSessionsLocked(); }
        }
        return ready;
    }

    public static int recommendedThreads(int cores, boolean conserve, boolean backgroundBatch) {
        if (conserve || cores < 4) return 2;
        if (cores >= 8) return backgroundBatch ? 4 : 3;
        return backgroundBatch ? 3 : 2;
    }

    private static boolean shouldConserve(Context context) {
        try {
            ActivityManager am = context.getSystemService(ActivityManager.class);
            if (am != null) {
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(info);
                if (info.lowMemory) return true;
            }
            PowerManager pm = context.getSystemService(PowerManager.class);
            if (pm != null && (pm.isPowerSaveMode()
                    || pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE)) {
                return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private OrtSession session(boolean copyModel) throws Exception {
        if (environment == null) environment=OrtEnvironment.getEnvironment();
        if (!copyModel && dino != null) return dino;
        if (copyModel && sscd != null) return sscd;
        File path=(copyModel?Kind.SSCD:Kind.DINO).file(app);
        try (OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(runtimeThreads);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            OrtSession session=environment.createSession(path.getAbsolutePath(),options);
            if (copyModel) sscd=session; else dino=session;
            return session;
        }
    }

    private void updateThreadPolicyLocked() {
        long now=android.os.SystemClock.elapsedRealtime();
        if (runtimeThreads>0 && now<nextPolicyCheck) return;
        int wanted=recommendedThreads(Runtime.getRuntime().availableProcessors(),shouldConserve(app),backgroundUsers>0);
        if (backgroundUsers>0) wanted=com.animeshelf.app.PerformanceBudget.inferenceThreads(wanted);
        if (runtimeThreads>0 && runtimeThreads!=wanted) closeSessionsLocked();
        runtimeThreads=wanted;
        nextPolicyCheck=now+30_000L;
    }

    private void ensureScratchLocked() {
        if (scratchBitmap == null || scratchBitmap.isRecycled()) {
            scratchBitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888);
            scratchCanvas = new Canvas(scratchBitmap);
        }
        if (scratchPaint == null) scratchPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        if (scratchPixels == null) scratchPixels = new int[EDGE * EDGE];
        if (scratchTensor == null) scratchTensor = new float[3 * EDGE * EDGE];
        if (scratchPooled == null) scratchPooled = new float[DIMS];
    }

    public Vectors encode(Bitmap bitmap, boolean extraCopyRegions) throws Exception {
        Kind missing=missing(app);
        if (missing!=null) throw new IOException("请先准备 "+missing.label+" 模型");
        synchronized (runtimeLock) {
            if (closed) throw new IllegalStateException("Model is closed");
            // Cached queries never enter encode. The same lock guards the benchmark's idle check.
            if (com.animeshelf.app.TagInference.benchmarkRunning())
                throw new IOException("正在进行模型测速，请结束测速后重试");
            updateThreadPolicyLocked();
            ensureScratchLocked();
            float ratio=EDGE/(float)Math.max(bitmap.getWidth(),bitmap.getHeight());
            float w=bitmap.getWidth()*ratio,h=bitmap.getHeight()*ratio;
            scratchFit.set((EDGE-w)/2,(EDGE-h)/2,(EDGE+w)/2,(EDGE+h)/2);
            scratchCanvas.drawColor(Color.WHITE);
            scratchCanvas.drawBitmap(bitmap,null,scratchFit,scratchPaint);
            byte[] semantic=dinoTokens(
                    (float[][][])infer(session(false),scratchBitmap,"last_hidden_state",scratchPixels,scratchTensor),
                    scratchFit, scratchPooled);
            OrtSession copies=session(true);
            int[][] regions=VisualFingerprint.REGIONS;
            int blocks=extraCopyRegions?regions.length:1;
            int dimensions=ImageSearchIndex.SSCD_DIMS;
            byte[] copy=new byte[blocks*dimensions];
            int bw=bitmap.getWidth(), bh=bitmap.getHeight();
            for (int i=0;i<blocks;i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int[] r=regions[i];
                scratchSrc.set(r[0]*bw/12,r[1]*bh/12,Math.max(r[0]*bw/12+1,r[2]*bw/12),
                        Math.max(r[1]*bh/12+1,r[3]*bh/12));
                scratchCanvas.drawColor(Color.WHITE);
                scratchCanvas.drawBitmap(bitmap,scratchSrc,scratchDest,scratchPaint);
                float[] embedding=((float[][])infer(copies,scratchBitmap,"image_embeds",scratchPixels,scratchTensor))[0];
                if (embedding.length!=dimensions) throw new IOException("SSCD 输出尺寸不符");
                quantizeUnit(embedding,copy,i*dimensions);
            }
            return new Vectors(semantic,copy);
        }
    }

    // All tensor wrappers are closed before the next invocation. Only the direct buffers and
    // row arrays survive, owned by one batch and protected by runtimeLock. Keep interactive
    // queries on the original path so a one-shot lookup does not retain a batch workspace.
    private static final class BatchBuffers {
        private static final int TOKENS=1+PATCHES*PATCHES;
        private final FloatBuffer input=floats(3*EDGE*EDGE);
        private final FloatBuffer output=floats(TOKENS*DIMS);
        private final float[][][] semantic=new float[1][TOKENS][DIMS];
        private final float[][] copies=new float[1][ImageSearchIndex.SSCD_DIMS];
        private static final long[] IMAGE={1,3,EDGE,EDGE};
        private static final long[] DINO_SHAPE={1,TOKENS,DIMS};
        private static final long[] COPY_SHAPE={1,ImageSearchIndex.SSCD_DIMS};

        private static FloatBuffer floats(int count) {
            return ByteBuffer.allocateDirect(count*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }

        Object run(OrtSession session,String name,float[] values) throws OrtException {
            boolean copy="image_embeds".equals(name);
            input.clear();
            input.put(values);
            input.flip();
            output.clear();
            if (copy) output.limit(ImageSearchIndex.SSCD_DIMS);
            try (var pixels=OnnxTensor.createTensor(environment,input,IMAGE);
                 var sink=OnnxTensor.createTensor(environment,output,copy?COPY_SHAPE:DINO_SHAPE);
                 var result=session.run(Collections.singletonMap("pixel_values",pixels),Collections.singletonMap(name,sink))) {
                output.rewind();
                if (copy) {
                    output.get(copies[0]);
                    return copies;
                }
                for (float[] row:semantic[0]) output.get(row);
                return semantic;
            }
        }
    }

    private Object infer(OrtSession session, Bitmap bitmap, String name,
                                int[] rgb, float[] values) throws OrtException {
        int size=EDGE*EDGE;
        bitmap.getPixels(rgb,0,EDGE,0,0,EDGE,EDGE);
        for (int c=0;c<3;c++) {
            int cOff=c*size;
            int shift=16-8*c;
            float mean=MEAN[c], invStd=1f/STD[c];
            for (int i=0;i<size;i++) {
                values[cOff+i]=(((rgb[i] >>> shift) & 255)/255f-mean)*invStd;
            }
        }
        if (backgroundBatch && !legacyOutput) {
            try {
                if (batchBuffers==null) batchBuffers=new BatchBuffers();
                return batchBuffers.run(session,name,values);
            } catch (OrtException | IllegalArgumentException | UnsupportedOperationException unavailable) {
                batchBuffers=null;
                legacyOutput=true;
                android.util.Log.w("ImageSearch","Batch output binding unavailable, retrying with standard output");
            }
        }
        try (OnnxTensor tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(values),new long[]{1,3,EDGE,EDGE});
             OrtSession.Result result=session.run(Collections.singletonMap("pixel_values",tensor),Collections.singleton(name))) {
            return result.get(0).getValue();
        }
    }

    private static void quantizeUnit(float[] source, byte[] output, int offset) throws IOException {
        double length=0;
        for(float value:source) length+=(double)value*value;
        if(!Double.isFinite(length)||length==0) throw new IOException("模型没有生成有效特征");
        double scale=127/Math.sqrt(length);
        for(int i=0;i<source.length;i++) output[offset+i]=(byte)Math.round(source[i]*scale);
    }

    public static byte[] dinoTokens(float[][][] output, RectF fit) throws IOException {
        return dinoTokens(output, fit, new float[DIMS]);
    }

    private static byte[] dinoTokens(float[][][] output, RectF fit, float[] pooled) throws IOException {
        if (output.length!=1 || output[0].length!=1+PATCHES*PATCHES || output[0][0].length!=DIMS)
            throw new IOException("DINOv2 输出尺寸不符");
        byte[] result=new byte[BLOCKS*DIMS];
        quantizeUnit(output[0][0],result,0);
        for (int region=1;region<BLOCKS;region++) {
            int[] box=VisualFingerprint.REGIONS[region==1?0:region];
            java.util.Arrays.fill(pooled, 0f);
            int count=0;
            for (int y=0;y<PATCHES;y++) for (int x=0;x<PATCHES;x++) {
                float px=(x+.5f)*14, py=(y+.5f)*14;
                float rx=(px-fit.left)*12/fit.width(), ry=(py-fit.top)*12/fit.height();
                if (rx<box[0] || rx>=box[2] || ry<box[1] || ry>=box[3]) continue;
                float[] token=output[0][1+y*PATCHES+x];
                for (int k=0;k<DIMS;k++) pooled[k]+=token[k];
                count++;
            }
            if (count>0) quantizeUnit(pooled,result,region*DIMS);
        }
        return result;
    }

    public static boolean releaseIdle() {
        synchronized (runtimeLock) {
            if (pendingRelease != null) {
                pendingRelease.cancel(false);
                pendingRelease = null;
            }
            if (users != 0) return false;
            closeSessionsLocked();
            return true;
        }
    }

    private static void closeSessionsLocked() {
        runtimeThreads=0;
        nextPolicyCheck=0;
        try { if (dino != null) dino.close(); } catch (Exception ignored) {}
        finally {
            dino = null;
            try { if (sscd != null) sscd.close(); } catch (Exception ignored) {}
            finally { sscd = null; }
        }
    }

    @Override public void close() {
        synchronized (runtimeLock) {
            if (closed) return;
            closed=true;
            batchBuffers=null;
            if (scratchBitmap != null && !scratchBitmap.isRecycled()) scratchBitmap.recycle();
            scratchBitmap = null;
            scratchCanvas = null;
            scratchPaint = null;
            scratchPixels = null;
            scratchTensor = null;
            scratchPooled = null;
            if (backgroundBatch) backgroundUsers--;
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
