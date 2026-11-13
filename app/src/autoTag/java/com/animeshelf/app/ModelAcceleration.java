package com.animeshelf.app;

import ai.onnxruntime.*;
import ai.onnxruntime.OrtHardwareDevice.OrtHardwareDeviceType;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.system.Os;
import android.util.JsonReader;
import java.io.*;
import java.util.*;

/** Device discovery and a per-model decision. Hardware labels require an executed QNN node. */
final class ModelAcceleration {
    private static final String EP="QNNExecutionProvider", PREFS="model_acceleration";
    private static final String REVISION="ort1.29-qnn2.7-r1";
    static final String[] MODES={"自动（NPU 优先）","GPU 优先","仅使用 CPU"};
    private static boolean registered;
    private static OrtEnvironment environment;

    static synchronized OrtEnvironment environment()throws OrtException{
        if(environment==null){
            OrtEnvironment env=OrtEnvironment.getEnvironment();
            env.setTelemetry(false);
            environment=env;
        }
        return environment;
    }

    enum Backend {
        NPU("Hexagon NPU","libQnnHtp.so",OrtHardwareDeviceType.NPU),
        GPU("Adreno GPU","libQnnGpu.so",OrtHardwareDeviceType.GPU),
        CPU("CPU",null,OrtHardwareDeviceType.CPU);
        final String label,library;
        final OrtHardwareDeviceType type;
        Backend(String label,String library,OrtHardwareDeviceType type){this.label=label;this.library=library;this.type=type;}
    }

    private final SharedPreferences prefs;
    private final String key;
    private final int mode;
    ModelAcceleration(Context c,AssistEngine engine){
        prefs=prefs(c);mode=mode(c);
        key=REVISION+"/"+Build.FINGERPRINT+"/"+engine.id+"/"+mode;
    }
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);}
    static int mode(Context c){return Math.max(0,Math.min(MODES.length-1,prefs(c).getInt("mode",0)));}
    static void mode(Context c,int mode){prefs(c).edit().putInt("mode",mode).apply();}
    static void reset(Context c){
        SharedPreferences p=prefs(c);
        p.edit().clear().putInt("mode",mode(c)).apply();
    }
    boolean forcedCpu(){return mode==2;}
    Backend[] order(){return mode==1?new Backend[]{Backend.GPU,Backend.NPU}:new Backend[]{Backend.NPU,Backend.GPU};}
    Backend saved(){return backend(prefs.getString(key,null));}
    String explanation(){return prefs.getString(key+"/summary","");}
    Backend interrupted(){return backend(prefs.getString(key+"/probe",null));}
    void probing(Backend b){prefs.edit().putString(key+"/probe",b.name()).commit();}
    void clearProbe(){prefs.edit().remove(key+"/probe").apply();}
    boolean skip(Backend b){return prefs.getBoolean(key+"/skip/"+b.name(),false);}
    void skipAfterInterruption(Backend b){
        prefs.edit().putBoolean(key+"/skip/"+b.name(),true).remove(key+"/probe").remove(key).apply();
    }
    void save(Backend backend,String explanation){
        SharedPreferences.Editor edit=prefs.edit().putString(key,backend.name()).putString(key+"/summary",explanation);
        if(backend==Backend.CPU)edit.remove(key+"/probe");
        edit.apply();
    }
    private static Backend backend(String value){
        if(value==null)return null;
        try{return Backend.valueOf(value);}catch(IllegalArgumentException e){return null;}
    }

    static synchronized List<OrtEpDevice> discover(Context c,OrtEnvironment env)throws Exception{
        String dir=c.getApplicationInfo().nativeLibraryDir;
        if(dir==null)return Collections.emptyList();
        if(!registered){
            String previous=Os.getenv("ADSP_LIBRARY_PATH");
            Os.setenv("ADSP_LIBRARY_PATH",dir+(previous==null||previous.isEmpty()?"":";"+previous),true);
            env.registerExecutionProviderLibrary(EP,new File(dir,"libonnxruntime_providers_qnn.so").getAbsolutePath());
            registered=true;
        }
        List<OrtEpDevice> devices=new ArrayList<>();
        for(OrtEpDevice d:env.getEpDevices())if(EP.equals(d.getEpName()))devices.add(d);
        return devices;
    }
    static OrtEpDevice device(List<OrtEpDevice> devices,Backend backend){
        for(OrtEpDevice d:devices)if(d.getDevice().getType()==backend.type)return d;
        // ORT's Android inventory can omit the Adreno adapter even if QNN's OpenCL backend
        // can open it. The QNN factory accepts an explicit backend_path on a Snapdragon EP.
        // The probe must still execute a real QNN kernel before this path can be reported.
        if(backend==Backend.GPU)
            for(OrtEpDevice d:devices)if(d.getDevice().getType()==OrtHardwareDeviceType.NPU)return d;
        return null;
    }
    static void configure(Context c,OrtSession.SessionOptions options,OrtEpDevice device,Backend backend)throws OrtException{
        Map<String,String> config=new HashMap<>();
        config.put("backend_path",new File(c.getApplicationInfo().nativeLibraryDir,backend.library).getAbsolutePath());
        if(backend==Backend.NPU){
            config.put("htp_performance_mode","balanced");
            config.put("htp_graph_finalization_optimization_mode","1");
        }
        options.addExecutionProvider(Collections.singletonList(device),config);
    }

    /** ORT Chrome trace: provider lives in the args of a Node event, not a session event. */
    static boolean usedQnn(JsonReader reader)throws IOException{
        reader.beginArray();
        while(reader.hasNext()){
            reader.beginObject();String cat=null;boolean delegated=false;
            while(reader.hasNext()){
                switch(reader.nextName()){
                    case "cat": cat=reader.nextString();break;
                    case "args":
                        reader.beginObject();
                        while(reader.hasNext()){
                            if("provider".equals(reader.nextName()))delegated=EP.equals(reader.nextString());
                            else reader.skipValue();
                        }
                        reader.endObject();break;
                    default: reader.skipValue();
                }
            }
            reader.endObject();
            if(delegated&&"Node".equals(cat))return true;
        }
        reader.endArray();return false;
    }

    static boolean comparable(float[] cpu,float[] candidate){
        if(cpu.length==0||cpu.length!=candidate.length)return false;
        int visible=0,changed=0;double sum=0;
        for(int i=0;i<cpu.length;i++){
            float a=cpu[i],b=candidate[i],delta=Math.abs(a-b);
            if(!Float.isFinite(a)||!Float.isFinite(b)||delta>.15f)return false;
            sum+=delta;
            if(Math.max(a,b)>=.15f){visible++;if(delta>.04f)changed++;}
        }
        return sum/cpu.length<=.004&&changed<=Math.max(1,visible/10);
    }
    static boolean faster(long baseline,long accelerated){return baseline>0&&accelerated>0&&accelerated<baseline*.90;}
    static String duration(long ns){
        return ns>=1_000_000_000L?String.format(Locale.ROOT,"%.1f 秒",ns/1_000_000_000d):Math.max(1,Math.round(ns/1_000_000d))+" 毫秒";
    }
}
