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
        try{if(BuildConfig.MODEL_ACCEL)return (TagInference)Class.forName("com.animeshelf.app.accel.AcceleratedTagModel")
                .getDeclaredConstructor(Context.class,AssistEngine.class,int.class,int.class,Consumer.class)
                .newInstance(context,engine,threads,remaining,status);
        }catch(java.lang.reflect.InvocationTargetException wrapped){
            Throwable cause=wrapped.getCause();if(cause instanceof Exception)throw (Exception)cause;if(cause instanceof Error)throw (Error)cause;throw wrapped;
        }
        return new AssistModel(context,engine,threads);
    }
    static void settings(android.app.Activity activity){
        try{Class.forName("com.animeshelf.app.accel.AccelerationPolicy").getDeclaredMethod("show",android.app.Activity.class).invoke(null,activity);}
        catch(ReflectiveOperationException error){Ui.toast(activity,"此安装包不含硬件加速");}
    }
}
