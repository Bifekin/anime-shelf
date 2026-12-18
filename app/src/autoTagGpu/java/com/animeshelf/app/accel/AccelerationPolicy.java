package com.animeshelf.app.accel;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.BatteryManager;
import com.animeshelf.app.PerformanceBudget;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistStore;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.Ui;
import java.util.*;

/** Decisions belong to the UI process, never to the disposable native worker. */
public final class AccelerationPolicy {
    public static final int AUTO_MINIMUM=256;
    static final String[] MODES={"自动比较 CPU／NPU／GPU","仅试验 NPU","仅试验 GPU","仅使用 CPU"};
    static final String REVISION="haruka448-qnn2.7-ort1.29-r1";
    public final SharedPreferences prefs;
    final String key;
    public final int mode;
    final AssistEngine engine;
    public AccelerationPolicy(Context c){this(c,AssistEngine.HARUKA);}
    public AccelerationPolicy(Context c,AssistEngine engine){
        this.engine=engine;
        prefs=c.getSharedPreferences("haruka_acceleration",0);mode=Math.max(0,Math.min(3,prefs.getInt("mode",0)));
        key=revision(engine)+"/"+Build.FINGERPRINT+"/"+mode;
    }
    static String revision(AssistEngine engine){return engine==AssistEngine.HARUKA?REVISION:engine.id+"-qnn2.7-ort1.29-r1";}
    static String soc(){return Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:Build.HARDWARE;}
    public static boolean elite(){return Build.VERSION.SDK_INT>=31&&soc().toUpperCase(Locale.ROOT).startsWith("SM8750");}
    public static boolean benchmarkRunning(){return AccelerationBenchmark.running();}
    static boolean constrained(Context context){
        if(PerformanceBudget.refresh(context))return true;
        try{
            BatteryManager battery=context.getSystemService(BatteryManager.class);
            if(battery==null)return false;
            int level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            return level>=0&&level<=15&&!battery.isCharging();
        }catch(RuntimeException unavailable){return true;}
    }
    public enum Route { CPU,NPU,GPU,COMPARE }
    public Route route(int remaining,boolean eligible,boolean limited,boolean compiled){
        if(!eligible||limited||mode==3)return Route.CPU;
        String backend=saved();
        if("CPU".equals(backend))return Route.CPU;
        if(compiled&&backend!=null&&order().contains(backend)&&!blocked(backend))return Route.valueOf(backend);
        return mode==0&&remaining>=AUTO_MINIMUM?Route.COMPARE:Route.CPU;
    }
    public String saved(){return prefs.getString(key+"/backend",null);}
    public String summary(){return prefs.getString(key+"/summary","");}
    public String pending(){return prefs.getString(key+"/pending",null);}
    public boolean blocked(String backend){return prefs.getBoolean(key+"/blocked/"+backend,false);}
    public void begin(String backend){prefs.edit().putString(key+"/pending",backend).commit();}
    public void clearPending(){if(pending()!=null)prefs.edit().remove(key+"/pending").commit();}
    public void block(String backend){
        SharedPreferences.Editor edit=prefs.edit().putBoolean(key+"/blocked/"+backend,true).remove(key+"/pending");
        if(backend.equals(saved()))edit.remove(key+"/backend");
        edit.commit();
    }
    private SharedPreferences.Editor result(String backend,String summary){
        return prefs.edit().putString(key+"/backend",backend).putString(key+"/summary",summary)
                .remove(key+"/blocked/"+backend).remove(key+"/pending");
    }
    public void save(String backend,String summary){result(backend,summary).commit();}
    void publish(String backend,String summary){result(backend,summary).apply();}
    public List<String> order(){return mode==1?List.of("NPU"):mode==2?List.of("GPU"):List.of("NPU","GPU");}
    public static boolean faster(long cpu,long candidate){return cpu>0&&candidate>0&&candidate<cpu*.9;}
    static String message(Throwable error){
        String value=error.getMessage();return value==null||value.trim().isEmpty()?error.getClass().getSimpleName():value;
    }
    public static boolean comparable(byte[] packedCpu,byte[] packedCandidate){
        byte[] a=AssistStore.unpack(packedCpu,AssistEngine.HARUKA.outputs),b=AssistStore.unpack(packedCandidate,AssistEngine.HARUKA.outputs);
        if(a==null||b==null)return false;
        int visible=0,changed=0;long deltaSum=0;
        for(int i=0;i<a.length;i++){
            int x=a[i]&255,y=b[i]&255,d=Math.abs(x-y);if(d>38)return false;
            deltaSum+=d;if(Math.max(x,y)>=38){visible++;if(d>10)changed++;}
        }
        return deltaSum/(double)a.length<=1.02&&changed<=Math.max(1,visible/10);
    }
    static String duration(long ns){return String.format(Locale.ROOT,"%.2f 秒",ns/1e9);}
    public static void show(Activity a){
        AssistEngine engine=AssistEngine.selected(a);if(!engine.haruka())engine=AssistEngine.HARUKA;
        AccelerationPolicy policy=new AccelerationPolicy(a,engine);
        String details=engine.shortTitle()+" 448 · "+soc()+"\n自动模式在待识别图片至少 "+AUTO_MINIMUM+" 张且设备状态适合时才首次比较。"
                +"已有可用测速结果时直接复用。小批量没有可用记录时使用 CPU。可在设置点「立即测速」，仅试验 NPU 或 GPU 时需先手动测速。"
                +"\n独立测速使用合成样本，批量任务首次比较使用本批图片。通过分数核对且实际执行硬件推理后才可用，自动模式还要求比 CPU 快 10% 以上。"
                +"\n\n最近结果\n"+(policy.summary().isEmpty()?"尚未比较":policy.summary());
        DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("Haruka 加速设置").setSingleChoiceItems(MODES,Math.max(0,Math.min(3,policy.mode)),(d,n)->{
            policy.prefs.edit().putInt("mode",n).apply();d.dismiss();Ui.toast(a,"将在下次识别任务生效");
        }).setPositiveButton("查看测速记录",(d,w)->DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("Haruka 加速诊断").setMessage(details)
                .setPositiveButton("复制记录",(x,y)->{a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Haruka 加速",details));Ui.toast(a,"已复制");})
                .setNegativeButton("关闭",null).show()))
                .setNeutralButton("立即测速",(d,w)->AccelerationBenchmark.offer(a,policy))
                .setNegativeButton("关闭",null).show());
    }
}
