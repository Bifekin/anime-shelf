package com.animeshelf.app;
import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;

/** Apply resource configuration before Activity creation can touch theme resources. */
public abstract class BaseGalleryActivity extends Activity {
    private String appliedTheme;
    private boolean filesRegistered;
    private final java.util.Map<String,java.util.Set<Long>> deletionTasks=new java.util.LinkedHashMap<>();
    private final android.content.BroadcastReceiver filesReceiver=new android.content.BroadcastReceiver(){@Override public void onReceive(Context context,android.content.Intent intent){if(!isFinishing()&&!isDestroyed()){
        String task=intent.getStringExtra("finishedFileTask");
        if(task!=null)checkDeletion(task);
        onFilesChanged();
    }}};
    void trackDeletion(String task,java.util.Collection<Long> ids){
        deletionTasks.put(task,new java.util.LinkedHashSet<>(ids));
        checkDeletion(task);
    }
    private void checkDeletion(String task){
        if(!deletionTasks.containsKey(task))return;
        TaskUi.worker.execute(()->{
            FileJobs.Summary result=FileJobs.get(this).summary(task);
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||result==null)return;
                if("COMPLETE".equals(result.status)){
                    java.util.Set<Long> ids=deletionTasks.remove(task);
                    if(ids!=null)fileSelectionCompleted(ids);
                }else if("PARTIAL".equals(result.status)||"PAUSED".equals(result.status)||"LIBRARY_CHANGED".equals(result.status))deletionTasks.remove(task);
            });
        });
    }
    void fileSelectionCompleted(java.util.Set<Long> ids){}
    void fileMoveCompleted(java.util.Set<Long> ids){}
    protected void onFilesChanged(){}
    @Override protected void onStart(){super.onStart();android.content.IntentFilter filter=new android.content.IntentFilter(getPackageName()+".FILES_CHANGED");if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(filesReceiver,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(filesReceiver,filter);filesRegistered=true;}
    @Override protected void onStop(){if(filesRegistered){unregisterReceiver(filesReceiver);filesRegistered=false;}super.onStop();}
    @Override protected void onPause(){AutoScan.pause(this);super.onPause();}
    private static final int PULL_SCAN_PERMISSION=7311;
    String pullScanFolder(){return null;}
    void requestPullScan(){
        if(MediaScanner.canRead(this,false)||MediaScanner.canRead(this,true)||!new StorageAccess(this).roots().isEmpty()){
            if(!ScanService.request(this,pullScanFolder()))Ui.toast(this,"暂时无法开始快速刷新，请重试");
            return;
        }
        int sdk=android.os.Build.VERSION.SDK_INT;
        String[] permissions=sdk>=34
                ?new String[]{android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO,android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED}
                :sdk>=33?new String[]{android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO}
                :new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE};
        requestPermissions(permissions,PULL_SCAN_PERMISSION);
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request!=PULL_SCAN_PERMISSION)return;
        if(MediaScanner.canRead(this,false)||MediaScanner.canRead(this,true))requestPullScan();
        else Ui.toast(this,"没有读取权限，无法扫描");
    }
    @Override protected void attachBaseContext(Context base){
        Configuration configuration=new Configuration(base.getResources().getConfiguration());
        String mode=base.getSharedPreferences("display",0).getString("theme","dark");
        appliedTheme=mode;
        int night=configuration.uiMode&Configuration.UI_MODE_NIGHT_MASK;
        if(this instanceof ViewerActivity||"dark".equals(mode))night=Configuration.UI_MODE_NIGHT_YES;
        else if("light".equals(mode))night=Configuration.UI_MODE_NIGHT_NO;
        configuration.uiMode=(configuration.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|night;
        super.attachBaseContext(base.createConfigurationContext(configuration));
    }
    @Override protected void onResume(){
        super.onResume();
        for(String task:deletionTasks.keySet())checkDeletion(task);
        if(this instanceof MainActivity||this instanceof GalleryActivity||this instanceof ViewerActivity)AutoScan.resume(this);
        String mode=getSharedPreferences("display",0).getString("theme","dark");
        if(!(this instanceof ViewerActivity)&&!java.util.Objects.equals(appliedTheme,mode)&&!isFinishing()){appliedTheme=mode;recreate();}
    }
}
