package com.animeshelf.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.FrameMetrics;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.LinearInterpolator;

import com.animeshelf.app.grid.MediaRecyclerView;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Gallery, query and feature preparation in a single benchmark process. No writes to media. */
final class MixedTrial {
    private static final int INTERVAL_MS=4000;
    private static final int QUERIES=12;
    private final Instrumentation instrument;
    private final AppDatabase db;
    private final File root;
    private final Consumer<String> log;
    private final int count;
    private final long[] expected=new long[48];
    private final HandlerThread receiver=new HandlerThread("BenchFrameReceiver");
    private final java.util.concurrent.ExecutorService executor=Executors.newSingleThreadExecutor();

    MixedTrial(Instrumentation instrument,AppDatabase db,File root,int count,Consumer<String> log) {
        this.instrument=instrument;
        this.db=db;
        this.root=root;
        this.count=count;
        this.log=log;
    }

    void run() throws Exception {
        Context context=instrument.getTargetContext();
        if (!SyntheticLibrary.EXPECTED.equals(context.getPackageName()) || count<10_000)
            throw new IllegalArgumentException("Use the benchmark package with at least 10000 files");
        PerformanceBudget.Mode original=PerformanceBudget.bind(context);
        receiver.start();
        Activity activity=null;
        try {
            for (int i=1;i<=48;i++) expected[i%48]=fingerprint(i);
            activity=openGallery(instrument);
            MediaRecyclerView grid=waitForGrid(instrument,activity);
            var modes=PerformanceBudget.Mode.values();
            for(int pass=-1;pass<3;pass++) {
                for(int turn=0;turn<3;turn++) {
                    var mode=modes[(pass+3+turn)%3];
                    measure(activity,grid,mode,pass);
                    if(pass<0)break;
                }
            }
        } finally {
            PerformanceBudget.choose(context,original);
            if (activity!=null) instrument.runOnMainSync(activity::finish);
            executor.shutdownNow();
            receiver.quitSafely();
            executor.awaitTermination(5,TimeUnit.SECONDS);
            receiver.join(5000);
        }
    }

    private static MediaRecyclerView locate(View v) {
        if (v instanceof MediaRecyclerView grid && grid.isShown() && grid.getChildCount()>0
                && grid.firstMediaPosition()>=0) return grid;
        if (v instanceof ViewGroup group) {
            for(int i=0;i<group.getChildCount();i++) {
                var grid=locate(group.getChildAt(i));
                if(grid!=null)return grid;
            }
        }
        return null;
    }

    private static Activity openGallery(Instrumentation instrument) {
        Intent intent=new Intent(instrument.getTargetContext(),MainActivity.class).putExtra("section",0)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return instrument.startActivitySync(intent);
    }

    /** First entry after synthetic library integrity checks, without the mixed test's decode warm-up. */
    static String entry(Instrumentation instrument) {
        long start=SystemClock.elapsedRealtime();
        Activity activity=openGallery(instrument);
        try {
            long launched=SystemClock.elapsedRealtime();
            MediaRecyclerView grid=waitForGrid(instrument,activity);
            long first=SystemClock.elapsedRealtime();
            long[] id={0};
            instrument.runOnMainSync(()->{
                int position=grid.firstMediaPosition();
                if (position>=0) id[0]=grid.mediaAdapter().getItem(position).id;
            });
            if(id[0]<=0) throw new AssertionError("Missing first media ID");
            return "entry launchMs="+(launched-start)+" observedMs="+(first-start)+" firstId="+id[0];
        } finally {
            instrument.runOnMainSync(activity::finish);
        }
    }

    private static MediaRecyclerView waitForGrid(Instrumentation instrument,Activity activity) {
        var grid=new AtomicReference<MediaRecyclerView>();
        long limit=SystemClock.elapsedRealtime()+20000;
        do {
            instrument.runOnMainSync(()->grid.set(locate(activity.getWindow().getDecorView())));
            if(grid.get()!=null) return grid.get();
            SystemClock.sleep(50);
        } while(SystemClock.elapsedRealtime()<limit);
        throw new AssertionError("Gallery not ready");
    }

    private long fingerprint(int id) throws IOException {
        File dir=new File(root,"set-"+((id-1)/100));
        File path=new File(dir,"pic-"+id+".jpg");
        if (Files.isSymbolicLink(dir.toPath()) || Files.isSymbolicLink(path.toPath())
                || !path.isFile() || path.length()>1_000_000) throw new IOException("Unexpected file");
        byte[] data=Files.readAllBytes(path.toPath());
        var bitmap=BitmapFactory.decodeByteArray(data,0,data.length);
        if (bitmap==null) throw new IOException("Decode failed");
        try {
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            if (w!=192 || h!=256) throw new IOException("Unexpected sample size");
            int[] rgb=new int[w*h];
            bitmap.getPixels(rgb,0,w,0,0,w,h);
            return Arrays.hashCode(new VisualFingerprint(new VisualFingerprint.Frame(w,h,rgb)).summary());
        } finally { bitmap.recycle(); }
    }

    private static final class Frames implements Window.OnFrameMetricsAvailableListener {
        final long[] samples=new long[2048];
        int n,lost;
        public void onFrameMetricsAvailable(Window window,FrameMetrics metrics,int dropped) {
            long time=metrics.getMetric(FrameMetrics.TOTAL_DURATION);
            if (time>0 && n<samples.length) samples[n++]=time;
            lost+=dropped;
        }
    }

    private void measure(Activity activity,MediaRecyclerView grid,PerformanceBudget.Mode mode,int pass) throws Exception {
        PerformanceBudget.choose(activity,mode);
        instrument.runOnMainSync(()->{
            grid.stopScroll();
            grid.setSelectionFromTop(0,0);
        });
        SystemClock.sleep(600);
        SmartRule rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("tagId","eq","4"));
        SearchSpec spec=new SearchSpec();
        spec.advanced=rule.toJson();
        spec.fold=false;
        LibraryQuery search=spec.query();
        search.grouping="none";
        search.sort="modified";
        search.ascending=false;
        int expectedRows=Math.min(72,count/997);
        int[] positions=new int[2];
        Frames frames=new Frames();
        Handler handler=new Handler(receiver.getLooper());
        long[] latency=new long[QUERIES];
        long idHash=0;
        long start;
        int decoded;
        long elapsed;
        boolean limited;
        try (var job=PerformanceBudget.batch(activity)) {
            limited=PerformanceBudget.refresh(activity);
            instrument.runOnMainSync(()->{
                positions[0]=grid.firstVisibleAdapterPosition();
                activity.getWindow().addOnFrameMetricsAvailableListener(frames,handler);
                grid.smoothScrollBy(0,grid.getHeight()*5,new LinearInterpolator(),INTERVAL_MS);
            });
            var stop=new AtomicBoolean();
            start=SystemClock.elapsedRealtime();
            var work=executor.submit(()->{
                int done=0;
                while(!stop.get() && !Thread.currentThread().isInterrupted()) {
                    PerformanceBudget.beforeDecode(activity);
                    if(stop.get())break;
                    int id=(done%count)+1;
                    if (fingerprint(id)!=expected[id%48]) throw new AssertionError("Feature mismatch");
                    done++;
                }
                return done;
            });
            try {
                for(int i=0;i<QUERIES;i++) {
                    long wait=start+(i+1L)*INTERVAL_MS/(QUERIES+1)-SystemClock.elapsedRealtime();
                    if (wait>0) Thread.sleep(wait);
                    limited|=PerformanceBudget.refresh(activity);
                    long requested=System.nanoTime();
                    List<Models.MediaItem> page=search.page(db,0,72);
                    latency[i]=System.nanoTime()-requested;
                    if(page.size()!=expectedRows)throw new AssertionError("Search size "+page.size());
                    long current=0;
                    for(var item:page) {
                        if(item.id%997!=0)throw new AssertionError("Unexpected tag member");
                        current=current*31+item.id;
                    }
                    if(i>0&&current!=idHash)throw new AssertionError("Unstable results");
                    idHash=current;
                }
                long wait=start+INTERVAL_MS-SystemClock.elapsedRealtime();
                if (wait>0) Thread.sleep(wait);
            } finally {
                stop.set(true);
                instrument.runOnMainSync(()->{
                    activity.getWindow().removeOnFrameMetricsAvailableListener(frames);
                    positions[1]=grid.firstVisibleAdapterPosition();
                });
            }
            decoded=work.get(20,TimeUnit.SECONDS);
            elapsed=SystemClock.elapsedRealtime()-start;
        }
        CountDownLatch flushed=new CountDownLatch(1);
        handler.post(flushed::countDown);
        if(!flushed.await(5,TimeUnit.SECONDS) || positions[1]<=positions[0] || frames.n<5 || decoded<=0)
            throw new AssertionError("Missing scroll, frames or background work: "+positions[0]+"/"+positions[1]+"/"+frames.n+"/"+decoded);
        Arrays.sort(latency);
        Arrays.sort(frames.samples,0,frames.n);
        log.accept("mixed mode="+mode+" pass="+pass+" elapsedMs="+elapsed+" decoded="+decoded+
                " moved="+(positions[1]-positions[0])+" frames="+frames.n+" droppedReports="+frames.lost+
                " frameP50Us="+frames.samples[(frames.n-1)/2]/1000+
                " frameP95Us="+frames.samples[(int)Math.ceil(frames.n*.95)-1]/1000+
                " searchP50Us="+(latency[QUERIES/2-1]+latency[QUERIES/2])/2000+
                " searchMaxUs="+latency[QUERIES-1]/1000+" hash="+Long.toHexString(idHash)+" limited="+limited);
    }
}
