package com.animeshelf.app.accel;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistModel;
import com.animeshelf.app.TagInference;
import java.util.*;
import java.util.function.*;

/** Haruka-only warm measurement, result validation and recoverable CPU fallback. */
public final class AcceleratedTagModel implements TagInference {
    private final Context context;
    private final AssistEngine engine;
    private final int threads;
    private final boolean manual;
    private final Consumer<String> status;
    private final AccelerationPolicy policy;
    private volatile AssistModel cpu;
    private volatile AcceleratorClient remote;
    private volatile boolean cancelled;
    private boolean decided,warmed;
    private String selected="CPU";
    private final List<Uri> examples=new ArrayList<>();
    private final List<byte[]> baseline=new ArrayList<>();
    private long cpuNs,nextResourceCheck;
    public AcceleratedTagModel(Context c,AssistEngine engine,int threads,int remaining,Consumer<String> status)throws Exception{
        this(c,new AccelerationPolicy(c,engine),threads,remaining,status,false);
    }
    static AcceleratedTagModel forBenchmark(Context c,AccelerationPolicy policy,Consumer<String> status)throws Exception{
        return new AcceleratedTagModel(c,policy,TagInference.benchmarkThreads(),0,status,true);
    }
    private AcceleratedTagModel(Context c,AccelerationPolicy policy,int threads,int remaining,
                                Consumer<String> status,boolean manual)throws Exception{
        this.context=c.getApplicationContext();this.policy=policy;this.engine=policy.engine;
        this.threads=threads;this.status=status;this.manual=manual;
        String pending=policy.pending();
        if(pending!=null){
            policy.block(pending);
            status.accept("上次 "+pending+" 初始化或测速被中断，可在加速设置中点「立即测速」重试");
        }
        if(!manual){
            boolean eligible=engine.haruka()&&AccelerationPolicy.elite();
            boolean limited=eligible&&AccelerationPolicy.constrained(context);
            AccelerationPolicy.Route route=policy.route(remaining,eligible,limited,
                    eligible&&!limited&&HarukaGraph.ready(context,engine,policy.saved()));
            decided=route!=AccelerationPolicy.Route.COMPARE;
            if(decided)selected=route.name();
            if(route==AccelerationPolicy.Route.CPU){
                String reason=limited?"（设备资源受限）":
                        eligible&&policy.mode!=3&&!"CPU".equals(policy.saved())?"（无可用测速缓存，可在设置中独立测速）":"";
                status.accept(engine.shortTitle()+" · CPU"+reason);
            }
        }
        if("CPU".equals(selected))cpu=cpuModel();
    }
    private AssistModel cpuModel()throws Exception{
        return engine.haruka()?new AssistModel(context,engine,threads,HarukaGraph.file(context,engine),null):new AssistModel(context,engine,threads);
    }
    private AcceleratorClient open(String backend,boolean allowCompile,BooleanSupplier stop)throws Exception{
        status.accept(engine.shortTitle()+" · 正在"+(allowCompile?"准备 "+backend+"，首次编译可能需要数分钟":"加载 "+backend+" 加速缓存"));
        policy.begin(backend);
        AcceleratorClient client=new AcceleratorClient(context,engine,backend,threads,allowCompile,stop);
        remote=client;
        return client;
    }
    @Override public boolean prefersPrefetchedPixels(){
        return remote==null&&"CPU".equals(selected)&&decided;
    }
    @Override public byte[] infer(Context c,Uri uri,BooleanSupplier stopped)throws Exception{
        Result r=inferPrepared(c,null,uri,stopped);
        return r==null?null:r.scores();
    }
    @Override public Result inferResult(Context c,Uri uri,BooleanSupplier stopped)throws Exception{
        return inferPrepared(c,null,uri,stopped);
    }
    @Override public Result inferPrepared(Context c,int[] preparedColors,Uri uri,BooleanSupplier stopped)throws Exception{
        BooleanSupplier stop=()->cancelled||stopped.getAsBoolean();if(stop.getAsBoolean())return null;
        if(!"CPU".equals(selected)&&SystemClock.elapsedRealtime()>=nextResourceCheck){
            nextResourceCheck=SystemClock.elapsedRealtime()+4000;
            if(AccelerationPolicy.constrained(context)){
                AcceleratorClient client=remote;remote=null;
                if(client!=null)client.close();
                policy.clearPending();selected="CPU";decided=true;
                status.accept("设备资源受限，本次切换到 CPU，保留测速选择");
            }
        }
        if(!"CPU".equals(selected)&&remote==null){
            try{open(selected,false,stop);decided=true;status.accept(usage(selected));}
            catch(Exception|LinkageError|OutOfMemoryError error){if(stop.getAsBoolean()){policy.clearPending();return null;}fallback(selected,error);}
        }
        if(remote!=null){
            try{Result res=remote.inferResult(uri,stop);policy.clearPending();return res;}
            catch(Exception|LinkageError|OutOfMemoryError error){if(stop.getAsBoolean()){policy.clearPending();return null;}fallback(selected,error);}
        }
        if(cpu==null)cpu=cpuModel();
        if(!decided&&!warmed){cpu.inferPrepared(context,preparedColors,uri,stop);warmed=true;}
        long start=System.nanoTime();
        Result res=cpu.inferPrepared(context,preparedColors,uri,stop);
        long elapsed=System.nanoTime()-start;
        if(res==null||res.scores()==null||stop.getAsBoolean())return null;
        if(!decided){
            examples.add(uri);baseline.add(res.scores());cpuNs+=elapsed;
            if(examples.size()==2)compare(stop);
        }
        return stop.getAsBoolean()?null:res;
    }
    static String usage(String backend){return "本次使用 "+backend+("CPU".equals(backend)?"":"＋CPU");}
    record Comparison(String backend,String report){
        Comparison(String message){this(null,message);}
    }
    Comparison benchmark(BooleanSupplier stopped)throws Exception{
        if(!manual)throw new IllegalStateException();
        BooleanSupplier stop=()->cancelled||stopped.getAsBoolean();
        status.accept("正在测量 CPU…");
        for(int i=-1;i<2;i++){
            if(stop.getAsBoolean()||AccelerationPolicy.constrained(context))return new Comparison("已停止测速，保留原选择");
            long start=System.nanoTime();
            Result result=AccelerationBenchmark.inferSample(cpu,context,Math.max(i,0),stop);
            if(result==null||stop.getAsBoolean())return new Comparison("已取消测速");
            if(i>=0){cpuNs+=System.nanoTime()-start;baseline.add(result.scores());}
        }
        return compare(stop);
    }

    private byte[] sample(AcceleratorClient target,int index,BooleanSupplier stop)throws Exception{
        return manual?target.sample(index,stop):target.infer(examples.get(index),stop);
    }

    // Keep cancellation and resource pressure separate from hardware failures. A partial
    // comparison may not replace a previously validated result or block a working backend.
    private Comparison compare(BooleanSupplier stop)throws Exception{
        decided=true;
        cpu.close();cpu=null;
        long best=cpuNs;
        String winner="CPU";
        StringBuilder report=new StringBuilder(engine.shortTitle()+(manual?" · 合成样本（不含读图）":" · 本批图片")
                +" · 热身后对照 "+baseline.size()+" 张\nCPU 平均 "+AccelerationPolicy.duration(cpuNs/baseline.size()));
        BooleanSupplier interrupted=new BooleanSupplier(){
            long next;
            boolean limited;
            @Override public boolean getAsBoolean(){
                if(stop.getAsBoolean())return true;
                long now=SystemClock.elapsedRealtime();
                if(!limited&&now>=next){next=now+1000;limited=AccelerationPolicy.constrained(context);}
                return limited;
            }
        };
        for(String backend:policy.order()){
            if(interrupted.getAsBoolean())break;
            if(!manual&&policy.blocked(backend)){report.append("\n").append(backend).append(" 已跳过上次失败的后端");continue;}
            try{
                AcceleratorClient candidate=open(backend,true,interrupted);
                sample(candidate,0,interrupted);
                long sum=0;
                for(int i=0;i<baseline.size();i++){
                    long start=System.nanoTime();
                    byte[] scores=sample(candidate,i,interrupted);
                    sum+=System.nanoTime()-start;
                    if(!AccelerationPolicy.comparable(baseline.get(i),scores))throw new IOException("与 CPU 推荐分数差异超过保护阈值");
                }
                if(!HarukaGraph.ready(context,engine,backend))throw new IOException("编译缓存不可复用");
                report.append("\n").append(backend).append("＋CPU 平均 ").append(AccelerationPolicy.duration(sum/baseline.size()));
                if(policy.mode!=0||AccelerationPolicy.faster(cpuNs,sum)&&sum<best){winner=backend;best=sum;}
            }catch(Exception|LinkageError|OutOfMemoryError error){
                if(interrupted.getAsBoolean())break;
                report.append("\n").append(backend).append(" · ").append(AccelerationPolicy.message(error));
            }finally{
                AcceleratorClient client=remote;remote=null;if(client!=null)client.close();
                policy.clearPending();
            }
        }
        baseline.clear();examples.clear();
        if(interrupted.getAsBoolean()){
            String reason=manual?"已停止测速，保留原选择":"设备资源受限，本次使用 CPU";
            if(!stop.getAsBoolean()&&!manual){status.accept(reason);cpu=cpuModel();}
            return new Comparison(reason);
        }
        selected=winner;
        if(!manual&&!"CPU".equals(winner))try{open(winner,false,stop);policy.clearPending();}
        catch(Exception|LinkageError|OutOfMemoryError error){
            if(stop.getAsBoolean()){policy.clearPending();return new Comparison("已取消测速");}
            policy.block(winner);report.append("\n重新加载失败 · ").append(AccelerationPolicy.message(error));selected="CPU";
        }
        if(stop.getAsBoolean())return new Comparison("已取消测速");
        report.append(manual?"\n下次识别使用 ":"\n本次使用 ").append(selected).append("CPU".equals(selected)?"":"＋CPU");
        String summary=report.toString();
        if(!manual){
            policy.save(selected,summary);
            status.accept(summary);
            if("CPU".equals(selected))cpu=cpuModel();
        }
        return new Comparison(selected,summary);
    }
    private void fallback(String backend,Throwable error)throws Exception{
        AcceleratorClient client=remote;remote=null;if(client!=null)client.close();
        policy.block(backend);selected="CPU";decided=true;
        String reason=engine.shortTitle()+" · CPU 回退\n"+backend+"："+AccelerationPolicy.message(error);policy.save("CPU",reason);status.accept(reason);
        cpu=cpuModel();
    }
    @Override public void cancel(){cancelled=true;AcceleratorClient client=remote;if(client!=null)client.cancel();AssistModel model=cpu;if(model!=null)model.cancel();}
    @Override public void close()throws Exception{
        AcceleratorClient client=remote;remote=null;try{if(client!=null)client.close();}finally{policy.clearPending();if(cpu!=null)cpu.close();}
    }
}
