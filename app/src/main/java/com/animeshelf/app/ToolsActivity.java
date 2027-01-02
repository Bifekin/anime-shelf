package com.animeshelf.app;
import com.animeshelf.app.security.AppLockManager;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.Gravity;
import android.widget.*;
import java.util.*;

public class ToolsActivity extends BaseGalleryActivity {
    AppDatabase db;StorageAccess storage;LinearLayout body,modelRow;boolean backupThumbnails,backupModels,backupIndex;boolean restoreOpen,restoreMigrate;
    String restoreUri,restoreName;AlertDialog restoreDialog;Button restoreFileButton;

    static final int CREATE_DIAGNOSTICS = 3111;
    private SettingsScroll scroll;
    private BackupStats backupStats;
    enum Page {
        HOME("设置"), BROWSE("浏览与操作"), STORAGE("图库与存储"), ORGANIZE("文件整理"),
        MODEL("模型与词典"), BACKUP("备份和还原"), PRIVACY("安全与隐私"), HELP("帮助与诊断");
        final String title;
        Page(String title){this.title=title;}
    }
    Page page=Page.HOME;
    private final Bundle positions=new Bundle();
    private SettingsRows.Nav appearanceRow,performanceRow,alertRow,storageRow,onlineRow;
    private TextView modelDetail,diagnosisDetail,permissionDetail,startupDetail;
    private int generation,detailsRequest;
    private volatile int modelRequest,summaryRequest;
    private boolean resumed,opening,loadingDetails,metadataHandled;
    private String lastAlert="";
    private SettingsTransfer transfer;
    private AlertDialog exportDialog;
    private EditText exportName;
    private CheckBox exportThumbs,exportModels,exportIndex;
    private boolean pickingExport;

    private void rememberPage(){
        if(scroll!=null)positions.putBundle(page.name(),scroll.position());
    }

    @Override boolean browsingPage(){
        return page==Page.HOME||page==Page.BROWSE||page==Page.HELP;
    }
    @Override protected boolean themeArtRestricted(){
        return page==Page.PRIVACY||super.themeArtRestricted();
    }

    void home(){open(Page.HOME);}
    void backupHome(){open(Page.BACKUP);}

    void open(Page next){
        if(isFinishing()||isDestroyed())return;
        rememberPage();
        if(backupStats!=null)backupStats.invalidate();
        backupStats=null;
        modelRow=null;
        modelDetail=diagnosisDetail=permissionDetail=startupDetail=null;
        appearanceRow=performanceRow=alertRow=storageRow=onlineRow=null;
        page=next;
        generation++;
        modelRequest++;
        summaryRequest++;
        loadingDetails=false;
        opening=false;
        // Retire the previous artwork before attaching a protected view hierarchy.
        if(page==Page.PRIVACY)recheckThemeArt();
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,page.title);
        if(page!=Page.HOME)bar.getChildAt(0).setOnClickListener(v->home());
        root.addView(bar);
        scroll=new SettingsScroll(this);
        Ui.themeOverlay(scroll,GalleryTone.of(this).settings);
        scroll.restorePosition(positions.getBundle(page.name()));
        body=scroll.body;
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        switch(page){
            case HOME -> directory();
            case BROWSE -> browsing();
            case STORAGE -> storagePage();
            case ORGANIZE -> organize();
            case MODEL -> models();
            case PRIVACY -> privacySettings();
            case HELP -> help();
            case BACKUP -> backupContents();
        }
        setContentView(root);
        SettingsUi.chrome(this,root);
        if(resumed)refreshPage();
    }

    static final class CacheStats {
        final long thumbBytes, thumbCount;
        final long modelBytes, modelCount;
        final long imageSearchDbBytes, imageSearchCount, imageSearchMmapBytes;
        CacheStats(long thumbBytes, long thumbCount, long modelBytes, long modelCount,
                   long imageSearchDbBytes, long imageSearchCount, long imageSearchMmapBytes) {
            this.thumbBytes = thumbBytes;
            this.thumbCount = thumbCount;
            this.modelBytes = modelBytes;
            this.modelCount = modelCount;
            this.imageSearchDbBytes = imageSearchDbBytes;
            this.imageSearchCount = imageSearchCount;
            this.imageSearchMmapBytes = imageSearchMmapBytes;
        }
    }

    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        db=AppDatabase.get(this);
        storage=new StorageAccess(this);
        transfer=getLastNonConfigurationInstance() instanceof SettingsTransfer retained
                ?retained:new SettingsTransfer();
        Page start=Page.HOME;
        if(saved!=null){
            Bundle anchors=saved.getBundle("positions");
            if(anchors!=null)positions.putAll(anchors);
            else{
                positions.putBundle("HOME",saved.getBundle("homePosition"));
                positions.putBundle("BACKUP",saved.getBundle("backupPosition"));
            }
            try{start=Page.valueOf(saved.getString("page",saved.getBoolean("backupPage")?"BACKUP":"HOME"));}
            catch(IllegalArgumentException ignored){}
            metadataHandled=saved.getBoolean("metadataHandled");
            pickingExport=saved.getBoolean("pickingExport");
            backupThumbnails=saved.getBoolean("backupThumbnails");
            backupModels=saved.getBoolean("backupModels");
            backupIndex=saved.getBoolean("backupIndex");
            restoreMigrate=saved.getBoolean("restoreMigrate");
            restoreUri=saved.getString("restoreUri");
            restoreName=saved.getString("restoreName");
        }
        open(start);
        if(saved!=null && !transfer.busy()){
            if(saved.getBoolean("inProgress"))Ui.toast(this,"上次操作已中断，请核对结果后再试");
            else if(saved.getBoolean("restoreOpen"))showRestore();
            else if(saved.containsKey("exportName"))backupDialog(saved.getString("exportName"));
        }
        if(!metadataHandled&&getIntent().hasExtra("resolveMetadata")){
            metadataHandled=true;
            long id=getIntent().getLongExtra("resolveMetadata",0);
            Models.MediaItem m=db.getMedia(id);
            if(m!=null)resolve(id,m.name);
        }
    }
    @Override public Object onRetainNonConfigurationInstance(){return transfer;}
    @Override protected void onResume(){
        super.onResume();
        if(themeRestarting())return;
        opening=false;
        resumed=true;
        transfer.attach(this);
        refreshPage();
    }
    @Override protected void onPause(){
        resumed=false;
        super.onPause();
    }
    private void refreshPage(){
        if(backupStats!=null)backupStats.load();
        if(page==Page.MODEL)refreshModelSummary();
        if(page==Page.HOME||page==Page.HELP)refreshDiagnostics();
        if(storageRow!=null)storageRow.value(storageHint());
        if(onlineRow!=null)onlineRow.value(OnlineSearchSite.summary(this));
        if(permissionDetail!=null)updateHint(permissionDetail,permissionHint());
    }
    @Override void onAppearanceChanged(){
        if(appearanceRow!=null)appearanceRow.value(appearance().summary(this));
    }
    @Override protected void onStop(){
        if(backupStats!=null)backupStats.invalidate();
        modelRequest++;
        summaryRequest++;
        detailsRequest++;
        loadingDetails=false;
        transfer.detach();
        appLock.stop();
        super.onStop();
    }
    private void section(String title){
        body.addView(SettingsRows.section(this,title));
    }
    private void section(String title,ContextHelp help){
        TextView label=SettingsRows.section(this,title);
        label.setPaddingRelative(label.getPaddingStart(),0,0,0);
        var line=ContextHelp.beside(label,help);
        line.setPadding(0,Ui.dp(this,4),0,0);
        body.addView(line);
    }
    private <T extends android.view.View> T add(String key,T row){
        scroll.identify(row,key);
        body.addView(row);
        return row;
    }
    // A departing row cannot be triggered twice. Toggles never pass through this gate.
    private Runnable once(Runnable action){
        int owner=generation;
        return ()->{
            if(owner!=generation||opening||isFinishing()||isDestroyed())return;
            opening=true;
            try{action.run();}
            finally{
                if(owner==generation)body.postDelayed(()->{
                    if(owner==generation)opening=false;
                },280);
            }
        };
    }
    private SettingsRows.Nav nav(String key,String title,String value,String tail,Runnable action){
        return add(key,SettingsRows.nav(this,key,title,value,tail,once(action)));
    }
    private void group(String key,Page target){
        nav(key,target.title,"","next",()->open(target));
    }
    private void updateHint(TextView detail,String text){
        if(text.contentEquals(detail.getText()))return;
        detail.setText(text);
        detail.setVisibility(text.isEmpty()?android.view.View.GONE:android.view.View.VISIBLE);
        android.view.View row=(android.view.View)detail.getParent();
        row.setContentDescription(row.getTag()+"，"+text);
    }
    private LinearLayout detail(int title,String hint,Runnable action,java.util.function.Consumer<TextView> bind){
        String label=getString(title);
        LinearLayout row=SettingsUi.row(this,label,hint,once(action),bind);
        row.setTag(label);
        return add("res:"+title,row);
    }
    private LinearLayout button(int title,String hint,Runnable action){
        return add("res:"+title,SettingsUi.row(this,getString(title),hint,once(action)));
    }
    private void button(String title,String hint,Runnable action){
        add(title,SettingsUi.row(this,title,hint,once(action)));
    }
    private final com.animeshelf.app.security.AppLockSettings appLock =
            new com.animeshelf.app.security.AppLockSettings(this,this::refreshPrivacy);
    private void refreshPrivacy(){if(page==Page.PRIVACY)open(Page.PRIVACY);}

    private void privacySettings(){
        boolean enabled=AppLockManager.isEnabled(this);
        String on=getString(R.string.settings_privacy_enabled),off=getString(R.string.settings_privacy_disabled);
        button(R.string.settings_app_lock,getString(enabled?R.string.settings_app_lock_enabled
                :R.string.settings_app_lock_disabled),appLock::toggle);
        if(enabled){
            button(R.string.settings_app_lock_change_pin,getString(R.string.settings_app_lock_change_pin_hint),
                    appLock::changePin);
            boolean biometric=AppLockManager.isBiometricEnabled(this);
            button(R.string.settings_app_lock_biometric,biometric?on:off,()->{
                if(!biometric&&!AppLockManager.canUseBiometric(this)){
                    Ui.toast(this,getString(R.string.settings_app_lock_biometric_enroll));return;
                }
                AppLockManager.setBiometricEnabled(this,!biometric);refreshPrivacy();
            });
            String[] labels={getString(R.string.settings_app_lock_timeout_now),
                    getString(R.string.settings_app_lock_timeout_30s),getString(R.string.settings_app_lock_timeout_1m),
                    getString(R.string.settings_app_lock_timeout_5m)};
            int index=AppLockManager.timeoutIndex(this);
            String timeout=getString(R.string.settings_app_lock_timeout);
            button(R.string.settings_app_lock_timeout,labels[index],()->DisplayOptions.choose(this,timeout,labels,index,selected->{
                AppLockManager.setTimeoutMs(this, AppLockManager.TIMEOUT_VALUES_MS[selected]);refreshPrivacy();
            }));
        }
        boolean secure=AppLockManager.isSecureScreenEnabled(this);
        button(R.string.settings_screen_protection,secure?on:off,()->{
            AppLockManager.setSecureScreenEnabled(this,!secure);
            refreshScreenProtection();refreshPrivacy();
        });
    }

    private void directory(){
        section("个性化与体验");
        appearanceRow=nav("appearance","外观与主题",appearance().summary(this),"next",
                ()->startActivity(new Intent(this,ThemeStudioActivity.class)));
        nav("browse",Page.BROWSE.title,StartupView.LABELS[StartupView.choice(this)],"next",()->open(Page.BROWSE));
        performanceRow=nav("performance","性能模式",PerformanceSettings.summary(this),"down",
                ()->PerformanceSettings.show(this,()->{
                    if(performanceRow!=null)performanceRow.value(PerformanceSettings.summary(this));
                }));
        section("图库管理");
        storageRow=nav("storage",Page.STORAGE.title,storageHint(),"next",()->open(Page.STORAGE));
        group("organize",Page.ORGANIZE);
        nav("model",Page.MODEL.title,"Haruka","next",()->open(Page.MODEL));
        onlineRow=nav("imageSearch","以图搜图",OnlineSearchSite.summary(this),"down",
                ()->OnlineSearchPanel.settings(this,()->{
                    if (onlineRow!=null) onlineRow.value(OnlineSearchSite.summary(this));
                }));
        section("数据与安全");
        nav("backup","备份与还原","","next",this::backupHome);
        nav("lock",getString(R.string.nav_dest_protection),"","next",()->startActivity(new Intent(this,VaultActivity.class)));
        nav("security",Page.PRIVACY.title,AppLockManager.isEnabled(this)?"应用锁已开启":"应用锁已关闭",
                "next",()->open(Page.PRIVACY));
        section("应用");
        nav("notifications","任务通知","系统设置","external",this::notifications);
        alertRow=nav("help",Page.HELP.title,lastAlert,"next",()->open(Page.HELP));
        alertRow.notice(!lastAlert.isEmpty());
        TextView version=Ui.muted(this,getString(R.string.app_name)+" "+BuildConfig.VERSION_NAME);
        version.setGravity(Gravity.CENTER);
        version.setTextSize(12);
        version.setPadding(0,Ui.dp(this,12),0,Ui.dp(this,8));
        Ui.themeText(version,GalleryTone.of(this).settings);
        body.addView(version);
    }
    private void notifications(){
        try{
            startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName()));
        }catch(ActivityNotFoundException|SecurityException unsupported){
            Ui.toast(this,"请从系统设置中打开次元相册的通知设置");
        }
    }
    private void browsing(){
        section("首页");
        detail(R.string.settings_startup_view,StartupView.LABELS[StartupView.choice(this)],
                ()->DisplayOptions.choose(this,getString(R.string.settings_startup_view),
                        StartupView.LABELS,StartupView.choice(this),index->{
                            StartupView.choose(this,index);
                            if(startupDetail!=null)updateHint(startupDetail,StartupView.LABELS[index]);
                        }),v->startupDetail=v);
        SharedPreferences prefs=getSharedPreferences("display",0);
        String key="hideHomeShortcuts";
        var shortcuts=SettingsRows.toggle(this,"显示首页底部快捷栏",null,!prefs.getBoolean(key,false),
                shown->prefs.edit().putBoolean(key,!shown).apply());
        shortcuts.hintWhenOff(getString(R.string.settings_hide_home_shortcuts_hint));
        add(key,shortcuts);
        section("缩略图浏览",ContextHelp.tip(this,"缩略图浏览",
                "显示分组标题时，分组依据跟随排序字段。原地展开堆叠高亮用边框区分不同堆叠。记住浏览位置可在返回文件夹时回到上次浏览的位置。"));
        toggle("显示分组标题",null,"showMediaGroupHeaders",true);
        toggle("原地展开堆叠高亮",null,DisplayOptions.PREF_INLINE_STACK_OUTLINE,true);
        toggle("记住浏览位置",null,"rememberFolderPosition",false);
        section("大图与标注");
        toggle("评级后自动切换下一张",null,"advanceRating",false);
        toggle("快速打标后自动切换下一张",null,"autoAdvanceQuickTag",false);
        section("操作反馈");
        toggle("触控震动",null,Haptics.PREF_ENABLED,true);
    }
    private void toggle(String label,String hint,String key,boolean initial){
        SharedPreferences prefs=getSharedPreferences("display",0);
        add(key,SettingsRows.toggle(this,label,hint,prefs.getBoolean(key,initial),on->{
            prefs.edit().putBoolean(key,on).apply();
            if(Haptics.PREF_ENABLED.equals(key))Haptics.install(this);
        }));
    }
    private String storageHint(){
        return Build.VERSION.SDK_INT>=30&&!StorageAccess.allFilesAccess()?"未授权":"";
    }
    private String permissionHint(){
        return getString(StorageAccess.allFilesAccess()?R.string.settings_all_files_on:R.string.settings_all_files_off);
    }
    private void storagePage(){
        detail(R.string.settings_all_files,permissionHint(),()->FilePermissionUi.explain(this),v->permissionDetail=v);
        button(R.string.settings_excluded_folders,getString(R.string.settings_excluded_folders_hint),()->startActivity(new Intent(this,ExcludedFoldersActivity.class)));
        button(R.string.settings_clear_thumb_cache,getString(R.string.settings_clear_thumb_cache_hint),this::clearCache);
        int request=generation;
        TaskUi.interactionWorker.execute(()->{
            String hint;
            try{hint=FeatureIndex.usage(db);}
            catch(RuntimeException unavailable){return;}
            if(hint.isEmpty())return;
            runOnUiThread(()->{
                if(request==generation&&!isFinishing()&&!isDestroyed())
                    button("清理模型特征索引",hint+" · 搜索时按需重建",this::clearFeatureIndex);
            });
        });
    }
    private void clearFeatureIndex(){
        TagUi.confirm(this,"清理模型特征索引？","保留识别结果、映射、标签和原图。数据库空间可供后续复用。",
                ()->TaskUi.load(this,"清理模型特征索引",()->{
                    FeatureIndex.clear(db.getWritableDatabase());
                    return "模型特征索引已清理";
                },message->{
                    Ui.toast(this,message);
                    if(page==Page.STORAGE)open(page);
                }));
    }
    private void clearCache(){
        DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("清理缩略图缓存")
                .setMessage("仅清理缩略图，浏览时会按需重建。壁纸、原图和标注不受影响。")
                .setNegativeButton("取消",null).setPositiveButton("清理",(dialog,which)->{
                    Context app=getApplicationContext();
                    ThumbnailLoader.get(app).clearCache(success->Ui.toast(app,
                            success?app.getString(R.string.settings_clear_thumb_cache_done):"部分缩略图缓存未能清理，请重试"));
                }).show());
    }
    private void organize(){
        section("整理规则",ContextHelp.tip(this,"整理规则",
                getString(R.string.origin_description)+"\n同名多格式自动堆叠可将同目录下的同名图片版本收在一起。"));
        button(R.string.origin_title,null,()->OriginSettings.open(this));
        button(R.string.auto_stack_title,null,()->StackUi.autoGroup(this));
        section("工具",ContextHelp.tip(this,"文件整理工具",
                "查找完全相同的文件会校验文件内容。图片堆叠按视觉相似度推荐分组，外观相似的图片可能是不同版本。"));
        button(R.string.settings_duplicates,null,this::duplicates);
        button("图片堆叠",null,
                ()->startActivity(new Intent(this,com.animeshelf.app.imagesearch.SimilarImagesActivity.class)));
        button(R.string.settings_large_files,null,()->openFilter("large",getString(R.string.settings_large_files_title)));
    }
    private void models(){
        modelRow=detail(R.string.settings_model_management,getString(R.string.settings_model_management_hint),
                ()->startActivity(new Intent(this,ModelManagementActivity.class)),v->modelDetail=v);
        button("Haruka Base 448 翻译词典","离线中英互查",
                ()->startActivity(new Intent(this,com.animeshelf.app.HarukaDictionaryActivity.class)));
    }
    private void refreshModelSummary(){
        if(modelDetail==null)return;
        int ticket=++modelRequest;
        TextView row=modelDetail;
        Context app=getApplicationContext();
        TaskUi.worker.execute(()->{
            if(ticket!=modelRequest)return;
            String result;
            try{result=ModelManagementActivity.summary(app);}
            catch(RuntimeException ignored){return;}
            if(result==null||result.isEmpty())return;
            runOnUiThread(()->{
                if(themeActive()&&ticket==modelRequest&&row==modelDetail)updateHint(row,result);
            });
        });
    }
    private void help(){
        button(R.string.settings_app_guide,null,
                ()->startActivity(new Intent(this,AppGuideActivity.class)));
        detail(R.string.settings_diagnostics,lastAlert.isEmpty()?getString(R.string.settings_diagnostics_empty):lastAlert,
                this::showDiagnostics,v->diagnosisDetail=v);
        body.addView(SettingsUi.note(this,getString(R.string.settings_footer_note,BuildConfig.VERSION_NAME)));
    }
    private void refreshDiagnostics(){
        int request=++summaryRequest;
        Context app=getApplicationContext();
        TaskUi.worker.execute(()->{
            if(request!=summaryRequest)return;
            String alert=DiagnosticLogs.indicator(DiagnosticLogs.list(app));
            runOnUiThread(()->{
                if(request!=summaryRequest||!themeActive())return;
                lastAlert=alert;
                if(alertRow!=null){
                    alertRow.value(alert);
                    alertRow.notice(!alert.isEmpty());
                }
                if(diagnosisDetail!=null)updateHint(diagnosisDetail,alert.isEmpty()
                        ?getString(R.string.settings_diagnostics_empty):alert);
            });
        });
    }

    private long queryCount(android.database.sqlite.SQLiteDatabase sql,String query){
        try{return android.database.DatabaseUtils.longForQuery(sql,query,null);}
        catch(Exception ignored){return -1L;}
    }
    private long[] thumbnailCacheStats(){
        try{
            return ThumbnailLoader.get(this).diskCacheStats();
        }catch(Exception ignored){
            return new long[]{0L,0L};
        }
    }
    CacheStats computeCacheStats(){
        long[] thumb=thumbnailCacheStats();
        android.database.sqlite.SQLiteDatabase sql=db.getReadableDatabase();
        long[] models=ModelRecommendationArchive.cacheStats(sql);
        long[] imageSearch=ImageSearchArchive.cacheStats(this,sql);
        return new CacheStats(thumb[0],thumb[1],models[0],models[1],imageSearch[0],imageSearch[1],imageSearch[2]);
    }
    String buildDiagnosticSummary(java.io.File[] logs){
        android.database.sqlite.SQLiteDatabase sql=db.getReadableDatabase();
        long media=queryCount(sql,"SELECT COUNT(*) FROM media WHERE deleted=0");
        long trashed=queryCount(sql,"SELECT COUNT(*) FROM media WHERE deleted=1");
        long tags=queryCount(sql,"SELECT COUNT(*) FROM tags");
        long albums=queryCount(sql,"SELECT COUNT(*) FROM albums");
        String vaultTree=getSharedPreferences("vault",0).getString("tree","");
        boolean noVault=vaultTree==null || vaultTree.trim().isEmpty();
        CacheStats stats=computeCacheStats();
        int logCount=logs==null?0:logs.length;
        StringBuilder sb=new StringBuilder();
        sb.append(getString(R.string.diag_app, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, AppDatabase.DB_VERSION))
                .append("\nAndroid SDK ").append(Build.VERSION.SDK_INT).append(" · ")
                .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                .append(getString(R.string.diag_media,diagnosticNumber(media),diagnosticNumber(trashed))).append('\n')
                .append(getString(R.string.diag_labels,diagnosticNumber(tags),diagnosticNumber(albums))).append('\n')
                .append(getString(noVault?R.string.diag_vault_off:R.string.diag_vault_on)).append("\n\n")
                .append(formatCacheBreakdown(stats)).append('\n')
                .append(getString(R.string.diag_logs,Ui.integer(logCount)));
        if(logCount>0){
            sb.append("\n\n").append(getString(R.string.diag_latest,DiagnosticLogs.label(logs[0],0))).append('\n');
            try{
                String text=DiagnosticLogs.read(logs[0]);
                sb.append(text.length()>1400?text.substring(0,1400)+"\n…":text);
            }catch(Exception e){
                sb.append(getString(R.string.diag_unavailable));
            }
        }
        return GalleryApplication.sanitizeDiagnosticText(sb.toString());
    }

    private String diagnosticNumber(long value) {
        return value<0?"—":Ui.integer(value);
    }
    void showDiagnostics(){
        if(loadingDetails)return;
        loadingDetails=true;
        int ticket=++detailsRequest,owner=generation;
        TaskUi.worker.execute(()->{
            java.io.File[] logs=DiagnosticLogs.list(this);
            boolean hasLogs=logs.length>0;
            String summary=buildDiagnosticSummary(logs);
            runOnUiThread(()->{
                if(ticket!=detailsRequest||generation!=owner)return;
                loadingDetails=false;
                if(!resumed||isFinishing()||isDestroyed())return;
                LinearLayout view=TagUi.column(this);
                int pad=Ui.dp(this,20);
                view.setPadding(pad,Ui.dp(this,8),pad,Ui.dp(this,12));

                if(hasLogs){
                    TextView logSubtitle=Ui.muted(this,DiagnosticLogs.label(logs[0],0));
                    logSubtitle.setTextSize(12);
                    logSubtitle.setSingleLine(true);
                    logSubtitle.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    logSubtitle.setPadding(0,0,0,Ui.dp(this,8));
                    view.addView(logSubtitle);
                }

                int maxScrollHeight=Ui.dp(this,Math.min(360,getResources().getConfiguration().screenHeightDp/2));
                MaxHeightScrollView scroller=new MaxHeightScrollView(this,maxScrollHeight);
                GradientDrawable cardBg=new GradientDrawable();
                cardBg.setColor(GalleryTone.of(this).card);
                cardBg.setCornerRadius(Ui.dp(this,10));
                cardBg.setStroke(Ui.dp(this,1),GalleryTone.of(this).edge);
                scroller.setBackground(cardBg);

                TextView msg=new TextView(this);
                msg.setText(summary);
                msg.setTextColor(getColor(R.color.text));
                msg.setTextSize(13);
                msg.setLineSpacing(Ui.dp(this,3),1f);
                msg.setPadding(Ui.dp(this,14),Ui.dp(this,12),Ui.dp(this,14),Ui.dp(this,12));
                msg.setTextIsSelectable(true);
                scroller.addView(msg,new FrameLayout.LayoutParams(-1,-2));
                view.addView(scroller,new LinearLayout.LayoutParams(-1,-2));

                SearchWrap actionRow=new SearchWrap(this,Gravity.END);
                LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,-2);
                rowLp.topMargin=Ui.dp(this,12);

                Button copyBtn=dialogActionButton(getString(R.string.settings_diagnostics_copy_short),false);
                copyBtn.setOnClickListener(v->{
                    android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    if(cm!=null)cm.setPrimaryClip(android.content.ClipData.newPlainText("AnimeShelfDiagnostics",summary));
                    Ui.toast(this,getString(R.string.settings_diagnostics_copied));
                });
                actionRow.addView(copyBtn,new LinearLayout.LayoutParams(-2,-2));

                Button exportBtn=dialogActionButton(getString(R.string.settings_diagnostics_export),true);
                exportBtn.setOnClickListener(v->chooseDiagnosticsDestination());
                actionRow.addView(exportBtn,new LinearLayout.LayoutParams(-2,-2));
                view.addView(actionRow,rowLp);

                AlertDialog.Builder dialog=new GalleryDialogBuilder(this)
                        .setTitle(getString(R.string.settings_diagnostics))
                        .setView(view);
                if(hasLogs){
                    dialog.setNeutralButton(getString(R.string.settings_diagnostics_clear_short),(d,w)->{
                TaskUi.worker.execute(()->{
                    boolean clean=true;
                    for(java.io.File f:logs)if(!f.delete()&&f.exists())clean=false;
                    boolean ok=clean;
                    runOnUiThread(()->{
                        if(isFinishing()||isDestroyed())return;
                        Ui.toast(this,ok?getString(R.string.settings_diagnostics_cleared):"部分日志未能清除");
                        if(page==Page.HELP||page==Page.HOME)refreshDiagnostics();
                    });
                });
                    });
                }
                DisplayOptions.plain(dialog.show());
            });
        });
    }
    private Button dialogActionButton(String label,boolean accent){
        Button b=Ui.button(this,label);
        b.setSingleLine(false);
        b.setHorizontallyScrolling(false);
        if(accent)ActionStyle.primary(b);
        return b;
    }
    private static final class MaxHeightScrollView extends ScrollView {
        private final int maxHeight;
        MaxHeightScrollView(Context context,int maxHeight){
            super(context);
            this.maxHeight=maxHeight;
        }
        @Override protected void onMeasure(int widthMeasureSpec,int heightMeasureSpec){
            int available=MeasureSpec.getMode(heightMeasureSpec)==MeasureSpec.UNSPECIFIED?maxHeight:
                    Math.min(maxHeight,MeasureSpec.getSize(heightMeasureSpec));
            int constrained=MeasureSpec.makeMeasureSpec(available,MeasureSpec.AT_MOST);
            super.onMeasure(widthMeasureSpec,constrained);
        }
    }
    private void chooseDiagnosticsDestination() {
        String stamp=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zip")
                    .putExtra(Intent.EXTRA_TITLE,"animeshelf-diagnostics-"+stamp+".zip"),CREATE_DIAGNOSTICS);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Ui.toast(this,getString(R.string.settings_diagnostics_export_error));
        }
    }

    private void exportDiagnosticsBundle(Uri destination) {
        TaskUi.worker.execute(()->{
            java.io.File zip=null;
            int feedback;
            try {
                String summary=buildDiagnosticSummary(DiagnosticLogs.list(this));
                zip=GalleryApplication.exportDiagnosticBundle(this,summary);
                DiagnosticLogs.save(this,destination,zip);
                feedback=R.string.settings_diagnostics_exported;
            } catch(Exception error) {
                feedback=R.string.settings_diagnostics_export_error;
            } finally {
                if(zip!=null)zip.delete();
            }
            int result=feedback;
            runOnUiThread(()->{
                if(!isFinishing() && !isDestroyed())Ui.toast(this,getString(result));
            });
        });
    }

    // 卡片和勾选项只共享本次进入备份页的统计。诊断和实际导出始终读取当前数据。
    private final class BackupStats {
        final TextView summary,refresh;
        CacheStats result;
        Runnable updateOptions;
        private volatile int generation;
        private boolean started;

        BackupStats(TextView summary){
            this.summary=summary;
            refresh=SettingsUi.actionPill(ToolsActivity.this,"重新统计",0,false,this::retry);
        }
        void retry(){
            if(refresh.isEnabled())reload();
        }
        void invalidate(){
            generation++;
            result=null;
            started=false;
        }
        void reload(){
            if(!started)return;
            invalidate();
            load();
        }
        void load(){
            if(backupStats!=this||started)return;
            started=true;
            int request=generation;
            refresh.setEnabled(false);
            summary.setText(R.string.backup_cache_calculating);
            if(updateOptions!=null)updateOptions.run();
            TaskUi.worker.execute(()->{
                if(request!=generation)return;
                CacheStats stats;
                try{stats=computeCacheStats();}
                catch(RuntimeException unavailable){stats=null;}
                CacheStats value=stats;
                runOnUiThread(()->{
                    if(request!=generation||backupStats!=this||isFinishing()||isDestroyed())return;
                    result=value;
                    refresh.setEnabled(true);
                    summary.setText(value==null?"暂时无法统计，请重试":formatCacheBreakdown(value));
                    if(updateOptions!=null)updateOptions.run();
                });
            });
        }
        String amount(long bytes,long count){
            return Ui.size(bytes)+" · "+Ui.integer(count)+" 项";
        }
        void showOptions(AlertDialog dialog,CheckBox thumbs,CheckBox models,CheckBox index){
            Runnable update=()->{
                if(!dialog.isShowing())return;
                String pending=refresh.isEnabled()?"暂时无法统计":"计算中…";
                thumbs.setText("备份缩略图（"+(result==null?pending:amount(result.thumbBytes,result.thumbCount))+"）");
                models.setText("备份模型推荐标签（"+(result==null?pending:amount(result.modelBytes,result.modelCount))+"）");
                index.setText("备份以图搜图索引（"+(result==null?pending:amount(result.imageSearchDbBytes,result.imageSearchCount))+"）");
            };
            updateOptions=update;
            dialog.setOnDismissListener(d->{
                if(updateOptions==update)updateOptions=null;
                if(exportDialog==dialog){
                    exportDialog=null;
                    exportName=null;
                    exportThumbs=exportModels=exportIndex=null;
                }
            });
            update.run();
        }
    }

    private void backupContents(){
        section("备份",ContextHelp.guide(this,"备份内容",
                "图库备份包含元数据、标签组、相册、封面、排序和显示设置。\n\n缩略图、模型推荐结果和以图搜图索引可以按需勾选，恢复后能减少重复计算。下方显示当前缓存占用，实际大小以导出为准。\n\n原媒体、XMP 和保险箱需要另行备份。",AppGuideActivity.Topic.BACKUP));
        button("备份","原媒体、XMP 和保险箱需另行备份",this::backupDialog);

        LinearLayout cacheCard=new LinearLayout(this);
        cacheCard.setOrientation(LinearLayout.VERTICAL);
        cacheCard.setPadding(Ui.dp(this,14),Ui.dp(this,12),Ui.dp(this,14),Ui.dp(this,12));
        GradientDrawable cacheBg=new GradientDrawable();
        cacheBg.setColor(GalleryTone.of(this).card);
        cacheBg.setCornerRadius(Ui.dp(this,10));
        cacheBg.setStroke(Ui.dp(this,1),GalleryTone.of(this).edge);
        cacheCard.setBackground(cacheBg);
        TextView cacheTitle=Ui.title(this,getString(R.string.backup_cache_title),13);
        cacheTitle.setTextColor(GalleryPalette.accent(this));
        TextView cacheBody=Ui.muted(this,getString(R.string.backup_cache_calculating));
        backupStats=new BackupStats(cacheBody);
        LinearLayout heading=new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(cacheTitle,new LinearLayout.LayoutParams(0,-2,1));
        heading.addView(backupStats.refresh);
        cacheCard.addView(heading);
        cacheBody.setTextColor(getColor(R.color.text));
        cacheBody.setTextSize(13);
        cacheBody.setLineSpacing(Ui.dp(this,4),1f);
        cacheBody.setPadding(0,Ui.dp(this,6),0,0);
        cacheCard.addView(cacheBody);
        LinearLayout.LayoutParams cacheLp=new LinearLayout.LayoutParams(-1,-2);
        cacheLp.setMargins(Ui.dp(this,16),Ui.dp(this,6),Ui.dp(this,16),Ui.dp(this,12));
        scroll.identify(cacheCard,"cache");
        body.addView(cacheCard,cacheLp);

        section("迁移");button("准备文件夹","在包含图片或视频的目录写入隐藏迁移记录",()->DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("准备文件夹").setMessage("将固定目录标识写入隐藏的 .AnimeShelf.ini，并校验文件内容。目录整体迁移时，请将隐藏记录、媒体和 XMP 一起复制。新设备还原时勾选「执行文件夹迁移」，应用可按原目录身份直接定位文件。").setPositiveButton("确定",(d,n)->transfer.prepare(this)).setNegativeButton("取消",null).show()));
        section("还原");button("还原","可使用目录记录加快匹配",()->showRestore());
    }
    private String formatCacheBreakdown(CacheStats stats){
        String thumbLine=getString(R.string.backup_cache_thumbs,
                Ui.size(stats.thumbBytes),Ui.integer(stats.thumbCount));
        String modelLine=getString(R.string.backup_cache_models,
                        Ui.size(stats.modelBytes),Ui.integer(stats.modelCount));
        String searchLine;
        if(stats.imageSearchMmapBytes>0){
            searchLine=getString(R.string.backup_cache_image_search_with_mmap,
                    Ui.size(stats.imageSearchDbBytes),
                    Ui.integer(stats.imageSearchCount),
                    Ui.size(stats.imageSearchMmapBytes));
        }else{
            searchLine=getString(R.string.backup_cache_image_search,
                    Ui.size(stats.imageSearchDbBytes),
                    Ui.integer(stats.imageSearchCount));
        }
        return thumbLine+"\n"+modelLine+"\n"+searchLine;
    }
    void backupDialog(){backupDialog(null);}
    private void backupDialog(String draftName){
        if(backupStats==null||exportDialog!=null&&exportDialog.isShowing())return;
        LinearLayout form=TagUi.column(this);
        form.setPadding(Ui.dp(this,24),0,Ui.dp(this,24),0);
        EditText name=new EditText(this);
        name.setSingleLine(true);
        name.setText(draftName!=null?draftName:new java.text.SimpleDateFormat("yyyy-MM-dd_HH_mm_ss",Locale.ROOT).format(new Date()));
        form.addView(name);
        CheckBox thumbs=new CheckBox(this);
        thumbs.setChecked(backupThumbnails);form.addView(thumbs);
        CheckBox models=new CheckBox(this);
        models.setChecked(backupModels);form.addView(models);
        CheckBox index=new CheckBox(this);
        index.setChecked(backupIndex);form.addView(index);
        AlertDialog dialog=DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("备份")
                .setMessage("图库数据和设置会随包保存。标签映射、全局忽略和不符合记录也会备份。"
                        +"勾选可带上缩略图和识别结果，换机时省去重复处理。原媒体、XMP 和保险箱请另行备份。")
                .setView(form).setPositiveButton("确定",(d,which)->{
                    backupThumbnails=thumbs.isChecked();backupModels=models.isChecked();backupIndex=index.isChecked();
                    String filename=name.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]","_");
                    if(filename.isEmpty())filename="次元相册-图库备份";
            try{
                pickingExport=true;
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                        .putExtra(Intent.EXTRA_TITLE,filename+".zip"),3);
            }catch(ActivityNotFoundException|SecurityException unavailable){
                pickingExport=false;
                Ui.toast(this,"无法选择备份位置");
            }
        }).setNegativeButton("取消",null).show());
        exportDialog=dialog;
        exportName=name;
        exportThumbs=thumbs;
        exportModels=models;
        exportIndex=index;
        backupStats.showOptions(dialog,thumbs,models,index);
    }
    void showRestore(){
        if(restoreDialog!=null&&restoreDialog.isShowing())return;restoreOpen=true;
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(Ui.dp(this,24),Ui.dp(this,8),Ui.dp(this,24),0);restoreFileButton=Ui.button(this,restoreUri==null?"选择备份文件":restoreName);restoreFileButton.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);restoreFileButton.setTextColor(GalleryPalette.accent(this));restoreFileButton.setAllCaps(false);restoreFileButton.setSingleLine(false);restoreFileButton.setOnClickListener(v->pick(4,"application/zip",false));form.addView(restoreFileButton,new LinearLayout.LayoutParams(-1,-2));
        CheckBox migrate=new CheckBox(this);ActionStyle.toggle(migrate);migrate.setText("执行文件夹迁移");migrate.setChecked(restoreMigrate);migrate.setOnCheckedChangeListener((button,value)->restoreMigrate=value);form.addView(migrate,new LinearLayout.LayoutParams(-1,-2));TextView hint=Ui.muted(this,"还原会替换当前图库，并先自动备份当前数据。备份中已有的缩略图、模型推荐标签和搜图索引会自动处理。复制了隐藏目录记录时可勾选迁移。");hint.setTextSize(12);hint.setPadding(0,Ui.dp(this,8),0,0);form.addView(hint);
        restoreDialog=DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("还原").setView(form)
                .setPositiveButton("确定",null).setNegativeButton("取消",null).create());
        restoreDialog.setOnDismissListener(dialog->restoreOpen=false);
        restoreDialog.show();
        DisplayOptions.plain(restoreDialog);
        for(int action:new int[]{-1,-2}){
            Button button=restoreDialog.getButton(action);
            button.setMinHeight(0);button.setMinimumHeight(0);
            android.view.ViewGroup.LayoutParams size=button.getLayoutParams();
            size.height=Ui.dp(this,40);button.setLayoutParams(size);
        }
        restoreDialog.getButton(-1).setOnClickListener(view->{
            if(restoreUri==null){Ui.toast(this,"请先选择备份文件");return;}
            Uri selected=Uri.parse(restoreUri);
            boolean migration=restoreMigrate;
            restoreDialog.dismiss();
            transfer.restore(this,selected,migration);
        });
    }

    void restored(org.json.JSONObject backup){
        if(backupStats!=null)backupStats.reload();
        String result="图库数据库已还原。";
        if(backup.has("migrationMatched"))result+="\n已核对并关联 "+backup.optInt("migrationMatched")
                +" 项，"+backup.optInt("migrationMissing")+" 项保留为离线记录。";
        else result+="\n请扫描图库核对文件关联。";
        int unreadable=backup.optInt("migrationInvalid")+backup.optInt("migrationUnreadable");
        if(unreadable>0)result+="\n未读取的目录或异常记录："+unreadable+"，未匹配的记录仍保留。";
        if(backup.optBoolean("restoreModelRecommendations"))result+="\n已导入 "+backup.optInt("modelRecommendationCount")
                +" 条模型推荐标签记录。媒体通过内容核对后即可查看。";
        if(backup.optBoolean("restoreImageSearchIndex"))result+="\n已导入 "+backup.optInt("imageSearchIndexCount")
                +" 条以图搜图索引。媒体核对通过后可直接复用。";
        else if(backup.optBoolean("imageSearchIndexIncluded"))result+="\n当前版本需要重新建立搜图索引。";
        if(backup.optInt("thumbnailCount")>0)result+="\n已还原 "+backup.optInt("restoredThumbnailCount")+" 张缩略图。";
        if(backup.has("thumbnailWarning"))result+="\n"+backup.optString("thumbnailWarning");
        new GalleryDialogBuilder(this).setTitle("还原完成").setMessage(result).setPositiveButton("关闭",null).show();
        sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
    }
    void selectedBackup(Uri uri){if("content".equals(uri.getScheme()))try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}restoreUri=uri.toString();restoreName=uri.getLastPathSegment();try(Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())restoreName=c.getString(0);}catch(Exception ignored){}try{StorageAccess.Ref ref=storage.resolved(new StorageAccess.Ref(uri,null));if(ref.file!=null)restoreName=ref.file.getAbsolutePath();else if("file".equals(uri.getScheme()))restoreName=uri.getPath();}catch(Exception ignored){}if(restoreName==null)restoreName="已选择备份文件";if(restoreDialog==null||!restoreDialog.isShowing())showRestore();restoreFileButton.setText(restoreName);}
    @Override public void onBackPressed(){if(page!=Page.HOME)home();else super.onBackPressed();}
    void pick(int request,String mime,boolean many){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,many).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),request);}
    void openFilter(String filter,String title){LibraryQuery q=new LibraryQuery();q.filter=filter;open(q,title);}
    void open(LibraryQuery q,String title){Intent it=new Intent(this,GalleryActivity.class);it.putExtra("query",q.json());it.putExtra("title",title);if("folder".equals(q.mode)&&q.descendants)it.putExtra(GalleryActivity.NESTED_FOLDER,true);startActivity(it);}
    void resolve(long id,String name){MetadataConflict.show(this,id,name,()->{});}
    void duplicates(){
        LibraryQuery query=new LibraryQuery();
        query.mode="duplicates";
        open(query,"完全相同的文件");
    }
    @Override protected void onSaveInstanceState(Bundle out){
        rememberPage();
        out.putBundle("positions",new Bundle(positions));
        out.putString("page",page.name());
        out.putBoolean("metadataHandled",metadataHandled);
        out.putBoolean("pickingExport",pickingExport);
        out.putBoolean("inProgress",transfer.busy());
        boolean draft=exportDialog!=null&&exportDialog.isShowing();
        if(draft)out.putString("exportName",exportName.getText().toString());
        out.putBoolean("backupThumbnails",draft?exportThumbs.isChecked():backupThumbnails);
        out.putBoolean("backupModels",draft?exportModels.isChecked():backupModels);
        out.putBoolean("backupIndex",draft?exportIndex.isChecked():backupIndex);
        out.putBoolean("restoreOpen",restoreOpen);
        out.putBoolean("restoreMigrate",restoreMigrate);
        out.putString("restoreUri",restoreUri);
        out.putString("restoreName",restoreName);
        super.onSaveInstanceState(out);
    }
    @Override protected void onDestroy(){
        if(exportDialog!=null)exportDialog.dismiss();
        if(restoreDialog!=null)restoreDialog.dismiss();
        super.onDestroy();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if (request == CREATE_DIAGNOSTICS) {
            if(result==RESULT_OK && data!=null && data.getData()!=null)exportDiagnosticsBundle(data.getData());
            return;
        }
        if(request==FilePermissionUi.REQUEST){
            if(permissionDetail!=null)updateHint(permissionDetail,permissionHint());
            if(StorageAccess.allFilesAccess()){
                MetadataQueue.changed(this);
                OfflineMedia.start(this,false,null,false);
            }else Ui.toast(this,"尚未开启统一文件授权");
            return;
        }
        if(request==3){
            if(!pickingExport)return;
            pickingExport=false;
        }
        if(result!=RESULT_OK||data==null||data.getData()==null)return;
        try{
            if(request==3)transfer.export(this,data.getData(),
                    new LibraryBackup.Options(backupThumbnails,backupModels,backupIndex));
            else if(request==4)selectedBackup(data.getData());

        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
}
