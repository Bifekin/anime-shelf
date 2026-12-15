package com.animeshelf.app.accel;

import android.app.*;
import android.content.*;
import android.os.Build;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistScanService;
import com.animeshelf.app.AssistStore;
import com.animeshelf.app.DisplayOptions;
import com.animeshelf.app.Ui;
import java.util.*;

/** Decisions belong to the UI process, never to the disposable native worker. */
public final class AccelerationPolicy {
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
    public String saved(){return prefs.getString(key+"/backend",null);}
    public String summary(){return prefs.getString(key+"/summary","");}
    public String pending(){return prefs.getString(key+"/pending",null);}
    public boolean blocked(String backend){return prefs.getBoolean(key+"/blocked/"+backend,false);}
    public void begin(String backend){prefs.edit().putString(key+"/pending",backend).commit();}
    public void clearPending(){prefs.edit().remove(key+"/pending").commit();}
    public void block(String backend){prefs.edit().putBoolean(key+"/blocked/"+backend,true).remove(key+"/pending").remove(key+"/backend").commit();}
    public void save(String backend,String summary){prefs.edit().putString(key+"/backend",backend).putString(key+"/summary",summary).remove(key+"/pending").commit();}
    public void reset(){
        SharedPreferences.Editor edit=prefs.edit();
        for(String name:prefs.getAll().keySet())if(name.startsWith(revision(engine)+"/"))edit.remove(name);
        edit.apply();
    }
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
        String details=engine.shortTitle()+" 448 · "+soc()+"\n自动模式首次在至少 8 张待识别图片时测速；首次编译可能需要数分钟，可以离开页面或暂停。"
                +"\nNPU／GPU 采用浮点推理，与 CPU 对照通过后才使用。自动模式仅保留快 10% 以上的后端。其他设备默认使用 CPU。"
                +"\n\n最近结果：\n"+(policy.summary().isEmpty()?"尚未比较":policy.summary());
        DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("Haruka 加速设置").setSingleChoiceItems(MODES,Math.max(0,Math.min(3,policy.mode)),(d,n)->{
            policy.prefs.edit().putInt("mode",n).apply();d.dismiss();Ui.toast(a,"将在下次识别任务生效");
        }).setPositiveButton("查看测速记录",(d,w)->DisplayOptions.plain(new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("Haruka 加速诊断").setMessage(details)
                .setPositiveButton("复制记录",(x,y)->{a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Haruka 加速",details));Ui.toast(a,"已复制");})
                .setNegativeButton("关闭",null).show()))
                .setNeutralButton("重新比较",(d,w)->{
                    if(AssistScanService.running){Ui.toast(a,"请先暂停当前识别任务");return;}
                    policy.reset();Ui.toast(a,"已清除 "+policy.engine.shortTitle()+" 测速记录；下次识别重新比较");
                }).setNegativeButton("关闭",null).show());
    }
}
