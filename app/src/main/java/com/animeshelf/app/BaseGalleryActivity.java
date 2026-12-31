package com.animeshelf.app;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockActivity;
import com.animeshelf.app.security.AppLockManager;

/** Apply resource configuration before Activity creation can touch theme resources. */
public abstract class BaseGalleryActivity extends Activity {
    private String appliedTheme,appliedAccent,appliedTone;
    private OnlineImageSearch online;
    private long appearanceRevision;
    private ThemeSpec appearanceSnapshot;
    private long snapshotRevision;
    private boolean appearanceActive, themeRestarting, privacyPrompt;
    final ThemeLayers layers = new ThemeLayers();
    private final Runnable privacyChanged = new PrivacyObserver(this);
    // Both visibility publishers live for the whole process. Neither those publishers
    // nor a pending UI callback should keep a discarded window and its artwork alive.
    private static final class PrivacyObserver implements Runnable {
        private final java.lang.ref.WeakReference<BaseGalleryActivity> target;
        PrivacyObserver(BaseGalleryActivity activity){
            target=new java.lang.ref.WeakReference<>(activity);
        }
        @Override public void run(){
            BaseGalleryActivity activity=target.get();
            if(activity==null)return;
            if(Looper.myLooper()!=Looper.getMainLooper())activity.runOnUiThread(this);
            else if(activity.appearanceActive)activity.onThemePrivacyChanged();
        }
    }
    ThemeSurface pageArt, drawerArt;

    boolean themeRestarting(){return themeRestarting;}
    boolean themeActive(){return appearanceActive&&!isFinishing()&&!isDestroyed();}
    private boolean supportsThemeArt(){
        return !(this instanceof VaultActivity || this instanceof AppLockActivity
                || this instanceof ViewerActivity || this instanceof EditorActivity);
    }
    /** Query-dependent privacy checks run after onCreate, and again before a worker can paint. */
    protected boolean themeArtRestricted(){return false;}
    // Editing and task windows are solid by default. Only browsing destinations
    // opt in, and a shared window can change purpose without a configuration change.
    boolean browsingPage(){return false;}
    static boolean managementFilter(String filter){
        return "trash".equals(filter)||"pending".equals(filter);
    }
    private boolean themeImagesAllowed(){
        return themeActive()&&supportsThemeArt()&&!(this instanceof ThemeStudioActivity)
                &&!privacyPrompt&&!themeArtRestricted()&&ThemeSpec.allowed(this);
    }
    final boolean allowsWallpaper(boolean drawer){
        return themeImagesAllowed()&&ThemeSpec.hasArt(this,drawer)
                &&(drawer||browsingPage()||appearance().allPages);
    }
    protected final void recheckThemeArt(){
        if(appearanceActive)onThemePrivacyChanged();
    }
    public final void themePrivacyPrompt(boolean visible){
        if(privacyPrompt==visible)return;
        privacyPrompt=visible;
        recheckThemeArt();
    }
    @Override public void onContentChanged(){
        super.onContentChanged();
        android.view.ViewGroup content=findViewById(android.R.id.content);
        if(content==null||!supportsThemeArt()||this instanceof ThemeStudioActivity)return;
        content.setTag(R.id.themeOwner,this);
        if(appearanceActive)bindWallpaper();
    }
    final void chromeReady(android.view.View root){
        if(appearanceActive&&root.getParent()==findViewById(android.R.id.content))bindWallpaper();
    }
    private void bindWallpaper(){
        android.view.ViewGroup content=findViewById(android.R.id.content);
        if(content==null||content.getChildCount()==0)return;
        if(!(content.getChildAt(0) instanceof android.view.ViewGroup root))return;
        if(pageArt!=null&&!pageArt.owns(root)){
            pageArt.clear();
            pageArt=null;
        }
        if(pageArt==null&&allowsWallpaper(false))
            pageArt=ThemeSurface.page(this,root);
        if(pageArt!=null)pageArt.refresh();
    }
    void onThemePrivacyChanged(){
        bindWallpaper();
        if(drawerArt!=null)drawerArt.refresh();
    }
    void onAppearanceChanged(){}
    final ThemeSpec appearance(){
        long current=ThemeSpec.revision(this);
        if(appearanceSnapshot==null||snapshotRevision!=current){
            appearanceSnapshot=ThemeSpec.load(this);
            snapshotRevision=current;
        }
        return appearanceSnapshot;
    }
    GalleryPalette palette;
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
                // A full file refresh also reloads the visible model badges.
                modelChangeHandler.removeCallbacks(modelChangeTask);
                onFilesChanged(intent.getLongExtra(StackRepository.EXTRA_CHANGE_SOURCE, 0L));
            } else if ((getPackageName() + ModelTasks.CHANGED).equals(action)) {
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
    protected boolean allowsAutoScan(){
        // Following a check result must not start an unrelated scan. Ordinary browsing keeps its policy.
        if (!(this instanceof ViewerActivity || this instanceof GalleryActivity)) return true;
        Intent launch=getIntent();
        return launch==null || !launch.getBooleanExtra(IntegrityReviewUi.FROM_REVIEW,false);
    }
    @Override protected void onStart(){
        super.onStart();
        refreshScreenProtection();
        IntentFilter filter = new IntentFilter(getPackageName() + ".FILES_CHANGED");
        filter.addAction(getPackageName() + ModelTasks.CHANGED);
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
        stopAppearance();
        modelChangeHandler.removeCallbacks(modelChangeTask);
        if (filesRegistered) {
            unregisterReceiver(filesReceiver);
            filesRegistered = false;
        }
        AppLockManager.onActivityStopped(this);
        super.onStop();
    }
    private void stopAppearance(){
        if(appearanceActive){
            appearanceActive=false;
            HiddenPrefs.observeVisibility(privacyChanged,false);
            AppLockManager.observeLock(privacyChanged,false);
            if(pageArt!=null)pageArt.clear();
            if(drawerArt!=null)drawerArt.clear();
        }
    }
    // Thumbnail menus, the viewer and the image query page share one foreground handoff.
    final void trackOnlineSearch(OnlineImageSearch request){
        closeOnline();
        online=request;
    }
    protected final void closeOnline(){
        if(online!=null){online.close();online=null;}
    }
    @Override protected void onDestroy(){
        closeOnline();
        super.onDestroy();
    }

    @Override protected void onPause(){
        if(online!=null)online.cancel();
        // A paused window can still be visible during a transition or in split screen.
        // Keep observing privacy until stop. Never leave a locked or private snapshot.
        if(appearanceActive&&(!themeImagesAllowed()
                ||AppLockManager.isEnabled(this)&&!isInMultiWindowMode()))stopAppearance();
        AutoScan.pause(this);
        super.onPause();
    }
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
        PerformanceBudget.bind(base);
        String mode=base.getSharedPreferences("display",0).getString("theme","dark");
        appliedTheme=mode;appliedAccent=GalleryPalette.stored(base);appliedTone=GalleryTone.stored(base);
        if(supportsThemeArt())appearanceRevision=ThemeSpec.revision(base);
        // The image canvas and its overlays stay dark. The viewer resolves its bars independently.
        int night=this instanceof ViewerActivity?Configuration.UI_MODE_NIGHT_YES:galleryNightMode(base,mode);
        configuration.uiMode=(configuration.uiMode&~Configuration.UI_MODE_NIGHT_MASK)|night;
        configuration.setLocale(java.util.Locale.SIMPLIFIED_CHINESE);
        super.attachBaseContext(base.createConfigurationContext(configuration));
        palette=new GalleryPalette(this,appliedAccent);
    }
    @Override protected void onResume(){
        super.onResume();
        closeOnline();
        refreshScreenProtection();
        if(themeRestarting)return;
        String mode=getSharedPreferences("display",0).getString("theme","dark");
        boolean themeChanged=!java.util.Objects.equals(appliedTheme,mode);
        boolean accentChanged=!java.util.Objects.equals(appliedAccent,GalleryPalette.stored(this));
        boolean toneChanged=!java.util.Objects.equals(appliedTone,GalleryTone.stored(this));
        if((themeChanged||accentChanged||toneChanged)&&!isFinishing()){
            themeRestarting=true;
            recreate();
            return;
        }
        if(supportsThemeArt()){
            long next=ThemeSpec.revision(this);
            if(next!=appearanceRevision){
                appearanceRevision=next;
                onAppearanceChanged();
            }
            if(!appearanceActive){
                appearanceActive=true;
                HiddenPrefs.observeVisibility(privacyChanged,true);
                AppLockManager.observeLock(privacyChanged,true);
            }
            onThemePrivacyChanged();
        }
        if(allowsAutoScan()&&(this instanceof MainActivity||this instanceof GalleryActivity||this instanceof ViewerActivity))AutoScan.resume(this);
    }
}
