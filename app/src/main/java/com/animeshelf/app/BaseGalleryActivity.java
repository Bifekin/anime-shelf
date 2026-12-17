package com.animeshelf.app;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import com.animeshelf.app.security.AppLockActivity;
import com.animeshelf.app.security.AppLockManager;

/** Apply resource configuration before Activity creation can touch theme resources. */
public abstract class BaseGalleryActivity extends Activity {
    private String appliedTheme,appliedAccent,appliedTone;
    GalleryPalette palette;
    private String appliedLanguage;
    private static final long MODEL_REFRESH_INTERVAL_MS = 800;
    private boolean filesRegistered;
    private final Handler modelChangeHandler = new Handler(Looper.getMainLooper());
    private final Runnable modelChangeTask = () -> {
        if (filesRegistered && !isFinishing() && !isDestroyed()) onModelStateChanged();
    };
    private final BroadcastReceiver filesReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!filesRegistered || isFinishing() || isDestroyed()) return;
            String action = intent.getAction();
            if ((getPackageName() + ".FILES_CHANGED").equals(action)) {
                onFilesChanged(intent.getLongExtra(StackRepository.EXTRA_CHANGE_SOURCE, 0L));
            } else if (BuildConfig.AUTO_TAG && (getPackageName() + ModelTasks.CHANGED).equals(action)) {
                String source = intent.getStringExtra(ModelTasks.EXTRA_SOURCE);
                if ((source == null || ModelTasks.ASSIST.equals(source) || "models".equals(source) || "tasks".equals(source))
                        && !modelChangeHandler.hasCallbacks(modelChangeTask)) {
                    modelChangeHandler.postDelayed(modelChangeTask, MODEL_REFRESH_INTERVAL_MS);
                }
            }
        }
    };
    static void clearSubmittedSelection(Activity activity,java.util.Collection<Long> ids){
        if(activity instanceof BaseGalleryActivity)((BaseGalleryActivity)activity).clearSubmittedSelection(new java.util.HashSet<>(ids));
    }
    protected void clearSubmittedSelection(java.util.Set<Long> ids){}
    protected void onFilesChanged(long stackSource){onFilesChanged();}
    protected void onFilesChanged(){}
    protected void onModelStateChanged(){}
    protected boolean allowsAutoScan(){return true;}
    @Override protected void onStart(){
        super.onStart();
        refreshScreenProtection();
        IntentFilter filter = new IntentFilter(getPackageName() + ".FILES_CHANGED");
        if (BuildConfig.AUTO_TAG) filter.addAction(getPackageName() + ModelTasks.CHANGED);
        String publisherPermission=getPackageName()+".permission.LIBRARY_EVENTS";
        if(android.os.Build.VERSION.SDK_INT>=33)
            registerReceiver(filesReceiver,filter,publisherPermission,null,Context.RECEIVER_NOT_EXPORTED);
        else
            registerReceiver(filesReceiver,filter,publisherPermission,null);
        filesRegistered=true;
        if(AppLockManager.onActivityStarted(this)){
            AppLockActivity.launch(this);
        }
    }
    public final void refreshScreenProtection() {
        if(this instanceof VaultActivity || this instanceof AppLockActivity)return;
        int secure=android.view.WindowManager.LayoutParams.FLAG_SECURE;
        if(AppLockManager.isSecureScreenEnabled(this))getWindow().addFlags(secure);
        else getWindow().clearFlags(secure);
    }
    @Override protected void onStop() {
        modelChangeHandler.removeCallbacks(modelChangeTask);
        if (filesRegistered) {
            unregisterReceiver(filesReceiver);
            filesRegistered = false;
        }
        AppLockManager.onActivityStopped(this);
        super.onStop();
    }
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
    static int galleryNightMode(Context context,String mode){
        if("dark".equals(mode))return Configuration.UI_MODE_NIGHT_YES;
        if("light".equals(mode))return Configuration.UI_MODE_NIGHT_NO;
        return context.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK;
    }
    @Override protected void attachBaseContext(Context base){
        Configuration configuration=new Configuration(base.getResources().getConfiguration());
        String mode=base.getSharedPreferences("display",0).getString("theme","dark");
        appliedTheme=mode;appliedAccent=GalleryPalette.stored(base);appliedTone=GalleryTone.stored(base);
        appliedLanguage=LocaleFormat.selectedLanguage(base);
        // The image canvas and its overlays stay dark. The viewer resolves its bars independently.
        int night=this instanceof ViewerActivity?Configuration.UI_MODE_NIGHT_YES:galleryNightMode(base,mode);
        configuration.uiMode=(configuration.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|night;
        LocaleFormat.applyLanguage(base,configuration);
        super.attachBaseContext(base.createConfigurationContext(configuration));
        palette=new GalleryPalette(this,appliedAccent);
    }
    @Override protected void onResume(){
        super.onResume();
        refreshScreenProtection();
        if(allowsAutoScan()&&(this instanceof MainActivity||this instanceof GalleryActivity||this instanceof ViewerActivity))AutoScan.resume(this);
        String mode=getSharedPreferences("display",0).getString("theme","dark");
        String lang=LocaleFormat.selectedLanguage(this);
        boolean themeChanged=!java.util.Objects.equals(appliedTheme,mode);
        boolean languageChanged=!java.util.Objects.equals(appliedLanguage,lang);
        boolean accentChanged=!java.util.Objects.equals(appliedAccent,GalleryPalette.stored(this));
        boolean toneChanged=!java.util.Objects.equals(appliedTone,GalleryTone.stored(this));
        if((themeChanged||languageChanged||accentChanged||toneChanged)&&!isFinishing()){
            appliedTone=GalleryTone.stored(this);
            appliedAccent=GalleryPalette.stored(this);
            appliedTheme=mode;
            appliedLanguage=lang;
            recreate();
        }
    }
}
