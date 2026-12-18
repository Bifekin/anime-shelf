package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import android.os.Debug;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.Consumer;

/** Production model selection and CPU preprocessing. No model download or changes to media. */
final class TagTrial {
    private TagTrial() {}
    static void run(Context context,File root,AssistEngine engine,int limit,Consumer<String> log) throws Exception {
        if(!SyntheticLibrary.EXPECTED.equals(context.getPackageName())
                || (limit!=10 && limit!=100 && limit!=1000))throw new IllegalArgumentException("Invalid trial");
        long stamp=SystemClock.elapsedRealtime();
        File file=AssistModel.file(context,engine);
        String sha=engine.haruka()?AssistModel.HARUKA_SHA:AssistModel.PIXAI_SHA;
        if(!valid(context,file,engine,sha)){
            File parent=context.getExternalFilesDir(null);
            if(parent==null||Files.isSymbolicLink(parent.toPath()))throw new IOException("No fixtures");
            File fixture=new File(parent,engine.haruka()?"haruka.onnx":"pixai.onnx");
            if(!fixture.isFile()||Files.isSymbolicLink(fixture.toPath())||fixture.length()!=AssistModel.size(engine))
                throw new IOException("Invalid fixture "+fixture.getName());
            if(!AssistModel.install(context,engine,Uri.fromFile(fixture),false,()->false,n->{})
                    ||!valid(context,file,engine,sha))throw new IOException("Install failed");
        }
        log.accept("tagModel="+engine.name()+" verifiedMs="+(SystemClock.elapsedRealtime()-stamp));
        PerformanceBudget.bind(context);
        try(var batch=PerformanceBudget.batch(context)){
            int threads=PerformanceBudget.inferenceThreads(AssistScanService.cpuThreads(limit,
                    Runtime.getRuntime().availableProcessors(),false));
            long start=SystemClock.elapsedRealtimeNanos();
            try(var model=TagInference.open(context,engine,threads,limit,message->log.accept("backend="+message));
                var scratch=engine.haruka()?null:new AssistModel.PixaiScratch()){
                if(!model.prefersPrefetchedPixels())throw new IOException("CPU test requires CPU inference");
                long ready=SystemClock.elapsedRealtimeNanos();
                log.accept("threads="+threads+" loadMs="+(ready-start)/1_000_000L);
                var digest=MessageDigest.getInstance("SHA-256");
                byte[][] expected=new byte[48][];
                long[] durations=new long[limit];
                long prepare=0,compute=0,bytes=0;
                for(int i=0;i<limit;i++){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    long mark=SystemClock.elapsedRealtimeNanos();
                    File dir=new File(root,"set-"+(i/100)),image=new File(dir,"pic-"+(i+1)+".jpg");
                    if(Files.isSymbolicLink(dir.toPath())||Files.isSymbolicLink(image.toPath())||
                            !image.isFile()||image.length()>1_000_000)throw new IOException("Unexpected media");
                    Uri uri=Uri.fromFile(image);
                    int[] pixels=AssistModel.decodePixels(context,uri,Files.readAllBytes(image.toPath()),engine,scratch);
                    long decoded=SystemClock.elapsedRealtimeNanos();
                    prepare+=decoded-mark;
                    var result=model.inferPrepared(context,pixels,uri,()->false);
                    durations[i]=SystemClock.elapsedRealtimeNanos()-decoded;
                    compute+=durations[i];
                    if(result==null || result.candidate()==null)throw new AssertionError("Missing result");
                    byte[] raw=AssistStore.unpack(result.scores(),engine.outputs);
                    if(raw==null||!Arrays.equals(result.candidate(),AssistRank.encodeCandidatesFromRaw(context,engine,raw)))
                        throw new AssertionError("Score/candidate mismatch");
                    digest.update(raw);
                    byte[] hash=digest.digest(result.candidate());
                    if(expected[i%48]==null)expected[i%48]=hash;
                    else if(!Arrays.equals(hash,expected[i%48]))throw new AssertionError("Repeated sample "+(i+1));
                    bytes+=result.scores().length+result.candidate().length;
                    int n=i+1;
                    if(n==1 || n==10 || n%50==0) {
                        long[] sorted=Arrays.copyOf(durations,n);
                        Arrays.sort(sorted);
                        log.accept("tagTrial n="+n+" elapsedMs="+(SystemClock.elapsedRealtimeNanos()-ready)/1_000_000L
                                +" prepareMs="+prepare/1_000_000L+" computeMs="+compute/1_000_000L
                                +" p50Ms="+sorted[(n-1)/2]/1_000_000L+" p95Ms="+sorted[(95*n-1)/100]/1_000_000L
                                +" resultBytes="+bytes+" samplePssKiB="+Debug.getPss());
                    }
                }
                Uri first=Uri.fromFile(new File(root,"set-0/pic-1.jpg"));
                var check=model.inferResult(context,first,()->false);
                digest.update(AssistStore.unpack(check.scores(),engine.outputs));
                if(!Arrays.equals(expected[0],digest.digest(check.candidate())))
                    throw new AssertionError("Prepared and uncached results differ");
                if(model.inferResult(context,first,()->true)!=null)throw new AssertionError("Cancellation ignored");
                for(byte[] value:expected) if(value!=null) digest.update(value);
                log.accept("tagTrial digest="+StorageAccess.hex(digest.digest())+" reference=OK cancelled=OK");
            }
        }
    }

    private static boolean valid(Context c,File file,AssistEngine engine,String sha) throws Exception {
        return file.isFile() && !Files.isSymbolicLink(file.toPath()) && file.length()==AssistModel.size(engine)
                && sha.equals(StorageAccess.hash(c,Uri.fromFile(file),()->false,new byte[128*1024]));
    }
}
