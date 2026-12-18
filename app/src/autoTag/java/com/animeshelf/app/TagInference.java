package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface TagInference extends AutoCloseable {
    record Result(byte[] scores,byte[] candidate) {}
    byte[] infer(Context context,Uri uri,BooleanSupplier stopped)throws Exception;
    default Result inferResult(Context context,Uri uri,BooleanSupplier stopped)throws Exception{
        byte[] scores=infer(context,uri,stopped);
        return scores==null?null:new Result(scores,null);
    }
    default Result inferPrepared(Context context,int[] preparedColors,Uri uri,BooleanSupplier stopped)throws Exception{
        return inferResult(context,uri,stopped);
    }
    default boolean prefersPrefetchedPixels(){return false;}
    void cancel();
    @Override void close()throws Exception;
    static TagInference open(Context context,AssistEngine engine,int threads,int remaining,Consumer<String> status)throws Exception{
        return new com.animeshelf.app.accel.AcceleratedTagModel(context,engine,threads,remaining,status);
    }
    static boolean benchmarkRunning(){
        return com.animeshelf.app.accel.AccelerationPolicy.benchmarkRunning();
    }
    static int benchmarkThreads(){
        return PerformanceBudget.inferenceThreads(AssistScanService.cpuThreads(
                com.animeshelf.app.accel.AccelerationPolicy.AUTO_MINIMUM,Runtime.getRuntime().availableProcessors(),false));
    }
    static void settings(android.app.Activity activity){
        com.animeshelf.app.accel.AccelerationPolicy.show(activity);
    }
}
