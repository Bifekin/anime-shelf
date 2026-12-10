package com.animeshelf.app.accel;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistModel;
import com.animeshelf.app.TagInference;
import java.util.*;
import java.util.function.*;

/** Haruka-only warm measurement, result validation and recoverable CPU fallback. */
public final class AcceleratedTagModel implements TagInference {
    private final Context context;
    private final AssistEngine engine;
    private final int threads,remaining;
    private final Consumer<String> status;
    private final AccelerationPolicy policy;
    private volatile AssistModel cpu;
    private volatile AcceleratorClient remote;
    private volatile boolean cancelled;
    private boolean decided,warmed;
    private String selected="CPU";
    private final List<Uri> examples=new ArrayList<>();
    private final List<byte[]> baseline=new ArrayList<>();
    private long cpuNs;
    public AcceleratedTagModel(Context c,AssistEngine engine,int threads,int remaining,Consumer<String> status)throws Exception{
        this.context=c.getApplicationContext();this.engine=engine;this.threads=threads;this.remaining=remaining;this.status=status;policy=new AccelerationPolicy(c,engine);
        String pending=policy.pending();
        if(pending!=null){policy.block(pending);status.accept("上次 "+pending+" 初始化或测速被中断，本次跳过；可在加速设置重新比较");}
        if(!engine.haruka()||policy.mode==3||!AccelerationPolicy.elite()){
            decided=true;status.accept(engine.title+" · CPU"+(engine.haruka()&&!AccelerationPolicy.elite()?"（当前加速包针对骁龙 8 Elite）":""));
        }else if(conserve()){
            decided=true;status.accept(engine.shortTitle()+" · CPU（当前处于省电、温度较高或内存不足状态）");
        }else if("CPU".equals(policy.saved())){decided=true;status.accept(usage("CPU"));}
        else if(policy.saved()==null&&policy.mode==0&&remaining<8){decided=true;status.accept(engine.shortTitle()+" · CPU（不足 8 张，避免首次加速编译等待）");}
        if(policy.saved()!=null&&!"CPU".equals(policy.saved())&&!decided){
            // Opening is deferred to infer(), where pause can interrupt the native-process wait.
            selected=policy.saved();
        }else cpu=cpuModel();
    }
    private AssistModel cpuModel()throws Exception{
        return engine.haruka()?new AssistModel(context,engine,threads,HarukaGraph.file(context,engine),null):new AssistModel(context,engine,threads);
    }
    private boolean conserve(){
        PowerManager p=context.getSystemService(PowerManager.class);
        android.app.ActivityManager m=context.getSystemService(android.app.ActivityManager.class);
        android.app.ActivityManager.MemoryInfo info=new android.app.ActivityManager.MemoryInfo();if(m!=null)m.getMemoryInfo(info);
        return info.lowMemory||p!=null&&(p.isPowerSaveMode()||p.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE);
    }
    private AcceleratorClient open(String backend,BooleanSupplier stop)throws Exception{
        status.accept(engine.shortTitle()+" · 正在准备 "+backend+"，首次编译可能需要数分钟；可以离开页面或暂停");
        policy.begin(backend);AcceleratorClient client=new AcceleratorClient(context,engine,backend,threads,stop);remote=client;return client;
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
        if(!"CPU".equals(selected)&&remote==null){
            try{open(selected,stop);decided=true;status.accept(usage(selected));}
            catch(Exception|LinkageError error){if(stop.getAsBoolean()){policy.clearPending();return null;}fallback(selected,error);}
        }
        if(remote!=null){
            try{Result res=remote.inferResult(uri,stop);policy.clearPending();return res;}
            catch(Exception|LinkageError error){if(stop.getAsBoolean()){policy.clearPending();return null;}fallback(selected,error);}
        }
        if(cpu==null)cpu=cpuModel();
        if(!decided&&!warmed){cpu.inferPrepared(context,preparedColors,uri,stop);warmed=true;}
        long start=System.nanoTime();
        Result res=cpu.inferPrepared(context,preparedColors,uri,stop);
        long elapsed=System.nanoTime()-start;
        if(res==null||res.scores()==null||stop.getAsBoolean())return null;
        if(!decided){
            examples.add(uri);baseline.add(res.scores());cpuNs+=elapsed;
            if(examples.size()>=Math.min(2,remaining))compare(stop);
        }
        return stop.getAsBoolean()?null:res;
    }
    static String usage(String backend){return "本次使用 "+backend+("CPU".equals(backend)?"":"＋CPU");}
    private void compare(BooleanSupplier stop)throws Exception{
        decided=true;cpu.close();cpu=null;
        long best=cpuNs;String winner="CPU";
        StringBuilder report=new StringBuilder(engine.shortTitle()+" · 同图热身后对照 "+examples.size()+" 张\nCPU 平均 "+AccelerationPolicy.duration(cpuNs/examples.size()));
        for(String backend:policy.order()){
            if(stop.getAsBoolean())break;
            if(policy.blocked(backend)){report.append("\n").append(backend).append("：已跳过上次失败的后端");continue;}
            try{
                AcceleratorClient candidate=open(backend,stop);
                candidate.infer(examples.get(0),stop);long sum=0;
                for(int i=0;i<examples.size();i++){
                    long start=System.nanoTime();byte[] scores=candidate.infer(examples.get(i),stop);sum+=System.nanoTime()-start;
                    if(!AccelerationPolicy.comparable(baseline.get(i),scores))throw new java.io.IOException("与 CPU 推荐分数差异超过保护阈值");
                }
                report.append("\n").append(backend).append("＋CPU 平均 ").append(AccelerationPolicy.duration(sum/examples.size()));
                if(policy.mode!=0||AccelerationPolicy.faster(cpuNs,sum)&&sum<best){winner=backend;best=sum;}
                policy.clearPending();
            }catch(Exception|LinkageError error){
                if(stop.getAsBoolean()){policy.clearPending();break;}
                policy.block(backend);report.append("\n").append(backend).append("：").append(AccelerationPolicy.message(error));
            }finally{AcceleratorClient client=remote;remote=null;if(client!=null)client.close();}
        }
        if(stop.getAsBoolean()){policy.clearPending();return;}
        selected=winner;
        if(!"CPU".equals(winner))try{open(winner,stop);policy.clearPending();}
            catch(Exception|LinkageError error){
                if(stop.getAsBoolean()){policy.clearPending();return;}
                policy.block(winner);report.append("\n重新加载失败：").append(AccelerationPolicy.message(error));selected="CPU";
            }
        report.append("\n本次使用 ").append(selected).append("CPU".equals(selected)?"":"＋CPU");
        policy.save(selected,report.toString());status.accept(report.toString());examples.clear();baseline.clear();
        if("CPU".equals(selected))cpu=cpuModel();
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
