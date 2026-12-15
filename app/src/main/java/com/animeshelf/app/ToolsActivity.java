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
    AppDatabase db;StorageAccess storage;LinearLayout body,modelRow;boolean backupThumbnails,backupModels,backupIndex;boolean restoreOpen,restoreMigrate,backupPage;
    String restoreUri,restoreName;AlertDialog restoreDialog;Button restoreFileButton;

    private SettingsScroll scroll;
    private Bundle homePosition,backupPosition;

    private void rememberPage(){
        if(scroll==null)return;
        if(backupPage)backupPosition=scroll.position();
        else homePosition=scroll.position();
    }

    private void startPage(LinearLayout page,boolean backup){
        rememberPage();
        backupPage=backup;
        scroll=new SettingsScroll(this);
        scroll.restorePosition(backup?backupPosition:homePosition);
        body=scroll.body;
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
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
        if(saved!=null){
            homePosition=saved.getBundle("homePosition");
            backupPosition=saved.getBundle("backupPosition");
            backupThumbnails=saved.getBoolean("backupThumbnails");
            backupModels=saved.getBoolean("backupModels");
            backupIndex=saved.getBoolean("backupIndex");
            restoreMigrate=saved.getBoolean("restoreMigrate");
            restoreUri=saved.getString("restoreUri");
            restoreName=saved.getString("restoreName");
        }
        if(saved!=null&&saved.getBoolean("backupPage"))backupHome();
        else home();
        if(saved!=null&&saved.getBoolean("restoreOpen"))showRestore();
        if(getIntent().hasExtra("resolveMetadata")){
            long id=getIntent().getLongExtra("resolveMetadata",0);
            Models.MediaItem m=db.getMedia(id);
            if(m!=null)resolve(id,m.name);
        }
    }
    @Override protected void onResume(){super.onResume();if(!backupPage)refreshModelSummary();}
    void section(String text){if(body.getChildCount()>0)SettingsUi.divider(body);body.addView(SettingsUi.section(this,text));}
    private LinearLayout button(int title,String hint,Runnable action){
        return button("res:"+title,getString(title),hint,action);
    }
    private void button(String title,String hint,Runnable action){
        button(title,title,hint,action);
    }
    private LinearLayout button(String key,String title,String hint,Runnable action){
        LinearLayout row=SettingsUi.row(this,title,hint,action);
        scroll.identify(row,key);
        body.addView(row);
        return row;
    }
    private final com.animeshelf.app.security.AppLockSettings appLock =
            new com.animeshelf.app.security.AppLockSettings(this,this::home);

    @Override protected void onStop(){appLock.stop();super.onStop();}

    private void privacySettings(){
        boolean enabled=AppLockManager.isEnabled(this);
        section(getString(R.string.settings_section_privacy));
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
                AppLockManager.setBiometricEnabled(this,!biometric);home();
            });
            String[] labels={getString(R.string.settings_app_lock_timeout_now),
                    getString(R.string.settings_app_lock_timeout_30s),getString(R.string.settings_app_lock_timeout_1m),
                    getString(R.string.settings_app_lock_timeout_5m)};
            int index=AppLockManager.timeoutIndex(this);
            String timeout=getString(R.string.settings_app_lock_timeout);
            button(R.string.settings_app_lock_timeout,labels[index],()->DisplayOptions.choose(this,timeout,labels,index,selected->{
                AppLockManager.setTimeoutMs(this, AppLockManager.TIMEOUT_VALUES_MS[selected]);home();
            }));
        }
        boolean secure=AppLockManager.isSecureScreenEnabled(this);
        button(R.string.settings_screen_protection,secure?on:off,()->{
            AppLockManager.setSecureScreenEnabled(this,!secure);
            refreshScreenProtection();home();
        });
    }

    void home(){
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);page.addView(SettingsUi.toolbar(this,getString(R.string.settings_title)));
        startPage(page,false);
        section(getString(R.string.settings_section_library));
        button(R.string.settings_all_files,StorageAccess.allFilesAccess()?getString(R.string.settings_all_files_on):getString(R.string.settings_all_files_off),()->FilePermissionUi.explain(this));
        button(R.string.settings_notifications,getString(R.string.settings_notifications_hint),()->startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName())));
        button(R.string.settings_excluded_folders,getString(R.string.settings_excluded_folders_hint),()->startActivity(new Intent(this,ExcludedFoldersActivity.class)));
        section(getString(R.string.settings_section_organize));
        button(R.string.origin_title,getString(R.string.origin_description),()->OriginSettings.open(this));
        button(R.string.auto_stack_title,getString(R.string.auto_stack_hint),()->StackUi.autoGroup(this));
        button(R.string.settings_duplicates,getString(R.string.settings_duplicates_hint),this::duplicates);
        if(BuildConfig.IMAGE_SEARCH)button(R.string.settings_similar,getString(R.string.settings_similar_hint),
                ()->startActivity(new Intent().setClassName(this,"com.animeshelf.app.imagesearch.SimilarImagesActivity")));
        button(R.string.settings_large_files,getString(R.string.settings_large_files_hint),()->openFilter("large",getString(R.string.settings_large_files_title)));
        if(BuildConfig.AUTO_TAG){
            section(getString(R.string.settings_section_ai));
            modelRow=button(R.string.settings_model_management,getString(R.string.settings_model_management_hint),
                    ()->startActivity(new Intent().setClassName(this,"com.animeshelf.app.ModelManagementActivity")));
            button("Haruka Base 448 翻译词典","中查英 / 英查中 · 离线双语标签词典查询",
                    ()->startActivity(new Intent().setClassName(this,"com.animeshelf.app.HarukaDictionaryActivity")));
        }else{
            modelRow=null;
        }
        privacySettings();
        section(getString(R.string.settings_section_backup));
        LinearLayout backupRow=button(R.string.settings_backup,getString(R.string.settings_backup_hint),this::backupHome);
        section(getString(R.string.settings_section_display));
        button(R.string.settings_startup_view,StartupView.LABELS[StartupView.choice(this)],()->DisplayOptions.choose(this,getString(R.string.settings_startup_view),
                StartupView.LABELS,StartupView.choice(this),index->{StartupView.choose(this,index);home();}));
        displayToggle(getString(R.string.settings_hide_home_shortcuts),getString(R.string.settings_hide_home_shortcuts_hint),"hideHomeShortcuts");
        displayToggle(getString(R.string.settings_show_media_group_headers),getString(R.string.settings_show_media_group_headers_hint),"showMediaGroupHeaders",true);
        displayToggle("原地展开堆叠高亮框","原地展开版本组时，在缩略图周边显示分组颜色边框",
                DisplayOptions.PREF_INLINE_STACK_OUTLINE,true);
        displayToggle(getString(R.string.settings_remember_position),getString(R.string.settings_remember_position_hint),"rememberFolderPosition");
        displayToggle(getString(R.string.settings_advance_rating),getString(R.string.settings_advance_rating_hint),"advanceRating");
        displayToggle(getString(R.string.settings_auto_advance_quick_tag),getString(R.string.settings_auto_advance_quick_tag_hint),"autoAdvanceQuickTag");
        displayToggle(getString(R.string.settings_haptic_feedback),getString(R.string.settings_haptic_feedback_hint),Haptics.PREF_ENABLED,true);
        String theme=getSharedPreferences("display",0).getString("theme","dark");
        String[] themeLabels={getString(R.string.settings_theme_dark),getString(R.string.settings_theme_light),getString(R.string.settings_theme_system)};
        button(R.string.settings_theme,"light".equals(theme)?themeLabels[1]:"system".equals(theme)?themeLabels[2]:themeLabels[0],()->new GalleryDialogBuilder(this).setTitle(getString(R.string.settings_theme)).setItems(themeLabels,(d,n)->{getSharedPreferences("display",0).edit().putString("theme",new String[]{"dark","light","system"}[n]).apply();recreate();}).show());
        button("主题色",GalleryPalette.of(this).label,()->GalleryPalette.choose(this));
        button("背景色调",GalleryTone.of(this).label,()->GalleryTone.choose(this));
        String currentLang=LocaleFormat.selectedLanguage(this);
        String[] langLabels={
                getString(R.string.settings_language_system),
                getString(R.string.settings_language_zh),
                getString(R.string.settings_language_en),
                getString(R.string.settings_language_ja)
        };
        button(R.string.settings_language,LocaleFormat.languageLabel(this,currentLang),()->new GalleryDialogBuilder(this)
                .setTitle(getString(R.string.settings_language))
                .setItems(langLabels,(d,n)->{
                    LocaleFormat.saveLanguage(this,LocaleFormat.LANGUAGE_CODES[n]);
                    recreate();
                }).show());
        button(R.string.settings_clear_thumb_cache,getString(R.string.settings_clear_thumb_cache_hint),()->{ThumbnailLoader.get(this).clearMemory();ThumbnailLoader.get(this).clearDisk();Ui.toast(this,getString(R.string.settings_clear_thumb_cache_done));});
        section(getString(R.string.settings_section_help));
        button(R.string.settings_app_guide,getString(R.string.settings_app_guide_hint),()->startActivity(new Intent(this,AppGuideActivity.class)));
        button(R.string.settings_diagnostics,diagnosticsSummary(),this::showDiagnostics);
        body.addView(SettingsUi.note(this,getString(R.string.settings_footer_note,BuildConfig.VERSION_NAME)));
        setContentView(page);SettingsUi.chrome(this,page);

        TaskUi.worker.execute(()->{
            CacheStats stats=computeCacheStats();
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||backupPage||backupRow.getParent()!=body)return;
                if(backupRow.getChildCount()>1&&backupRow.getChildAt(1) instanceof TextView){
                    String summary="缩略图 "+Ui.size(stats.thumbBytes)
                            +" · 模型推荐 "+Ui.size(stats.modelBytes)
                            +" · 以图识图 "+Ui.size(stats.imageSearchDbBytes);
                    ((TextView)backupRow.getChildAt(1)).setText(summary);
                }
            });
        });
        refreshModelSummary();
    }
    private void refreshModelSummary(){
        if(!BuildConfig.AUTO_TAG||modelRow==null)return;
        LinearLayout targetRow=modelRow;
        Context app=getApplicationContext();
        TaskUi.worker.execute(()->{
            String summary=null;
            try{
                Object result=Class.forName("com.animeshelf.app.ModelManagementActivity")
                        .getMethod("summary",Context.class).invoke(null,app);
                if(result instanceof String s&&!s.isEmpty())summary=s;
            }catch(Exception ignored){}
            if(summary==null)return;
            String text=summary;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||backupPage||modelRow!=targetRow)return;
                if(targetRow.getChildCount()>1&&targetRow.getChildAt(1) instanceof TextView detail){
                    detail.setText(text);
                    targetRow.setContentDescription(getString(R.string.settings_model_management)+"，"+text);
                }
            });
        });
    }
    private void displayToggle(String label,String hint,String key){
        displayToggle(label,hint,key,false);
    }
    private void displayToggle(String label,String hint,String key,boolean defaultValue){
        android.content.SharedPreferences settings=getSharedPreferences("display",0);
        Switch control=new Switch(this);
        control.setText(label);
        control.setContentDescription(label+"，"+hint);
        control.setTextColor(getColor(R.color.text));
        control.setMinHeight(Ui.dp(this,48));
        control.setPadding(Ui.dp(this,16),0,Ui.dp(this,16),0);
        control.setChecked(settings.getBoolean(key,defaultValue));
        control.setOnCheckedChangeListener((button,on)->{
            settings.edit().putBoolean(key,on).apply();
            if(Haptics.PREF_ENABLED.equals(key))Haptics.install(this);
        });
        scroll.identify(control,key);
        body.addView(control);
        TextView description=Ui.muted(this,hint);
        description.setTextSize(13);
        description.setPadding(Ui.dp(this,16),0,Ui.dp(this,16),Ui.dp(this,8));
        scroll.identify(description,key+":hint");
        body.addView(description);
    }
    private String diagnosticsSummary(){
        java.io.File dir=new java.io.File(getFilesDir(),"crashes");
        java.io.File[] logs=dir.listFiles((d,name)->name.endsWith(".log"));
        int count=logs==null?0:logs.length;
        return LocaleFormat.diagnosticLogs(this,count);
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
        String vaultStatus=(vaultTree==null||vaultTree.trim().isEmpty())?"未配置":"已配置（加密锁定）";
        CacheStats stats=computeCacheStats();
        int logCount=logs==null?0:logs.length;
        StringBuilder sb=new StringBuilder();
        sb.append("应用版本：").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append("Schema 版本：").append(AppDatabase.DB_VERSION).append('\n');
        sb.append("系统环境：Android SDK ").append(Build.VERSION.SDK_INT).append(" (").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(")\n");
        sb.append("媒体计数：").append(media>=0?media:"未知");
        if(trashed>0)sb.append("（回收站 ").append(trashed).append("）");
        sb.append('\n');
        sb.append("标签 / 相册：").append(tags>=0?tags:"未知").append(" / ").append(albums>=0?albums:"未知").append('\n');
        sb.append("保险箱：").append(vaultStatus).append('\n');
        sb.append("缩略图缓存：").append(Ui.size(stats.thumbBytes)).append("（").append(stats.thumbCount).append(" 项）\n");
        sb.append("模型推荐数据缓存：").append(Ui.size(stats.modelBytes)).append("（").append(stats.modelCount).append(" 项）\n");
        sb.append("以图识图数据缓存：").append(Ui.size(stats.imageSearchDbBytes)).append("（").append(stats.imageSearchCount).append(" 项");
        if(stats.imageSearchMmapBytes>0){
            sb.append("，本地加速缓存 ").append(Ui.size(stats.imageSearchMmapBytes));
        }
        sb.append("）\n");
        sb.append("崩溃/ANR 日志：").append(logCount).append(" 份");
        if(logCount>0){
            sb.append("\n\n最近诊断日志 (").append(logs[0].getName()).append(")：\n");
            try{
                byte[] raw=java.nio.file.Files.readAllBytes(logs[0].toPath());
                String text=GalleryApplication.sanitizeDiagnosticText(new String(raw,java.nio.charset.StandardCharsets.UTF_8));
                sb.append(text.length()>1400?text.substring(0,1400)+"\n…":text);
            }catch(Exception e){
                sb.append("无法读取日志: ").append(e.getMessage());
            }
        }
        return GalleryApplication.sanitizeDiagnosticText(sb.toString());
    }
    void showDiagnostics(){
        TaskUi.worker.execute(()->{
            java.io.File dir=new java.io.File(getFilesDir(),"crashes");
            java.io.File[] logs=dir.listFiles((d,name)->name.endsWith(".log"));
            boolean hasLogs=logs!=null&&logs.length>0;
            if(hasLogs){
                java.util.Arrays.sort(logs,java.util.Comparator.comparingLong(java.io.File::lastModified).reversed());
            }
            String summary=buildDiagnosticSummary(logs);
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                LinearLayout view=TagUi.column(this);
                int pad=Ui.dp(this,20);
                view.setPadding(pad,Ui.dp(this,8),pad,Ui.dp(this,12));

                if(hasLogs){
                    TextView logSubtitle=Ui.muted(this,logs[0].getName());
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
                exportBtn.setOnClickListener(v->exportDiagnosticsBundle(summary));
                actionRow.addView(exportBtn,new LinearLayout.LayoutParams(-2,-2));
                view.addView(actionRow,rowLp);

                AlertDialog.Builder dialog=new GalleryDialogBuilder(this)
                        .setTitle(getString(R.string.settings_diagnostics))
                        .setView(view);
                if(hasLogs){
                    dialog.setNeutralButton(getString(R.string.settings_diagnostics_clear_short),(d,w)->{
                        for(java.io.File f:logs)f.delete();
                        Ui.toast(this,getString(R.string.settings_diagnostics_cleared));
                        home();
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
    private void exportDiagnosticsBundle(String summary){
        TaskUi.worker.execute(()->{
            try{
                java.io.File zip=GalleryApplication.exportDiagnosticBundle(this,summary);
                runOnUiThread(()->{
                    if(isFinishing()||isDestroyed())return;
                    Ui.toast(this,getString(R.string.settings_diagnostics_exported,zip.getName()));
                });
            }catch(Exception error){
                runOnUiThread(()->{
                    if(!isFinishing()&&!isDestroyed())Ui.toast(this,SidecarManager.message(error));
                });
            }
        });
    }
    void backupHome(){
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);LinearLayout bar=SettingsUi.toolbar(this,"备份和还原");bar.getChildAt(0).setOnClickListener(v->home());page.addView(bar);
        startPage(page,true);
        section("备份");button("备份","图库数据、元数据、标签组、相册、封面、排序和显示设置",this::backupDialog);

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
        cacheCard.addView(cacheTitle);
        TextView cacheBody=Ui.muted(this,getString(R.string.backup_cache_calculating));
        cacheBody.setTextColor(getColor(R.color.text));
        cacheBody.setTextSize(13);
        cacheBody.setLineSpacing(Ui.dp(this,4),1f);
        cacheBody.setPadding(0,Ui.dp(this,6),0,0);
        cacheCard.addView(cacheBody);
        LinearLayout.LayoutParams cacheLp=new LinearLayout.LayoutParams(-1,-2);
        cacheLp.setMargins(Ui.dp(this,16),Ui.dp(this,6),Ui.dp(this,16),Ui.dp(this,12));
        scroll.identify(cacheCard,"cache");
        body.addView(cacheCard,cacheLp);

        section("迁移");button("准备文件夹","在包含图片或视频的目录写入隐藏迁移记录",()->DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("准备文件夹").setMessage("将固定目录标识写入隐藏的 .AnimeShelf.ini，并校验文件内容。目录整体迁移时，请将隐藏记录、媒体和 XMP 一起复制。新设备还原时勾选「执行文件夹迁移」，应用可按原目录身份直接定位文件。").setPositiveButton("确定",(d,n)->TaskUi.run(this,"准备文件夹",p->FolderMigration.prepare(this,p),null)).setNegativeButton("取消",null).show()));
        section("还原");button("还原","自动还原备份中的数据，可使用目录记录加快匹配",()->showRestore());setContentView(page);SettingsUi.chrome(this,page);

        TaskUi.worker.execute(()->{
            CacheStats stats=computeCacheStats();
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||!backupPage||cacheCard.getParent()!=body)return;
                cacheBody.setText(formatCacheBreakdown(stats));
            });
        });
    }
    private String formatCacheBreakdown(CacheStats stats){
        String thumbLine=getString(R.string.backup_cache_thumbs,
                LocaleFormat.fileSize(this,stats.thumbBytes),LocaleFormat.integer(this,stats.thumbCount));
        String modelLine=BuildConfig.AUTO_TAG
                ?getString(R.string.backup_cache_models,
                        LocaleFormat.fileSize(this,stats.modelBytes),LocaleFormat.integer(this,stats.modelCount))
                :getString(R.string.backup_cache_models,
                        LocaleFormat.fileSize(this,stats.modelBytes),LocaleFormat.integer(this,stats.modelCount))
                        +"（"+getString(R.string.backup_cache_disabled)+"）";
        String searchLine;
        if(stats.imageSearchMmapBytes>0){
            searchLine=getString(R.string.backup_cache_image_search_with_mmap,
                    LocaleFormat.fileSize(this,stats.imageSearchDbBytes),
                    LocaleFormat.integer(this,stats.imageSearchCount),
                    LocaleFormat.fileSize(this,stats.imageSearchMmapBytes));
        }else{
            searchLine=getString(R.string.backup_cache_image_search,
                    LocaleFormat.fileSize(this,stats.imageSearchDbBytes),
                    LocaleFormat.integer(this,stats.imageSearchCount));
        }
        if(!BuildConfig.IMAGE_SEARCH){
            searchLine+="（"+getString(R.string.backup_cache_disabled)+"）";
        }
        return thumbLine+"\n"+modelLine+"\n"+searchLine;
    }
    void backupDialog(){
        LinearLayout form=TagUi.column(this);
        form.setPadding(Ui.dp(this,24),0,Ui.dp(this,24),0);
        EditText name=new EditText(this);
        name.setSingleLine(true);
        name.setText(new java.text.SimpleDateFormat("yyyy-MM-dd_HH_mm_ss",Locale.ROOT).format(new Date()));
        form.addView(name);
        CheckBox thumbs=new CheckBox(this);
        thumbs.setText("备份缩略图（计算中…）");thumbs.setChecked(backupThumbnails);form.addView(thumbs);
        CheckBox models=new CheckBox(this);
        models.setText(BuildConfig.AUTO_TAG?"备份模型推荐标签（计算中…）":"备份模型推荐标签（"+getString(R.string.backup_cache_disabled)+"）");
        models.setChecked(backupModels);models.setEnabled(BuildConfig.AUTO_TAG);form.addView(models);
        CheckBox index=new CheckBox(this);
        index.setText(BuildConfig.IMAGE_SEARCH?"备份以图搜图索引（计算中…）":"备份以图搜图索引（"+getString(R.string.backup_cache_disabled)+"）");
        index.setChecked(backupIndex);index.setEnabled(BuildConfig.IMAGE_SEARCH);form.addView(index);
        AlertDialog dialog=DisplayOptions.plain(new GalleryDialogBuilder(this).setTitle("备份")
                .setMessage("图库数据和设置会随包保存。"+(BuildConfig.AUTO_TAG
                        ?"图库-模型标签映射、全局忽略和不符合记录也会备份。":"")
                        +"勾选可带上缩略图和识别结果，换机时省去重复处理。原媒体、XMP 和保险箱请另行备份。")
                .setView(form).setPositiveButton("确定",(d,which)->{
                    backupThumbnails=thumbs.isChecked();backupModels=BuildConfig.AUTO_TAG&&models.isChecked();backupIndex=BuildConfig.IMAGE_SEARCH&&index.isChecked();
                    String filename=name.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]","_");
                    if(filename.isEmpty())filename="次元相册-图库备份";
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                            .putExtra(Intent.EXTRA_TITLE,filename+".zip"),3);
                }).setNegativeButton("取消",null).show());
        TaskUi.worker.execute(()->{
            CacheStats stats=computeCacheStats();
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||!dialog.isShowing())return;
                thumbs.setText("备份缩略图（"+LocaleFormat.fileSize(this,stats.thumbBytes)+" · "+LocaleFormat.integer(this,stats.thumbCount)+" 项）");
                String modelDetail=LocaleFormat.fileSize(this,stats.modelBytes)+" · "+LocaleFormat.integer(this,stats.modelCount)+" 项";
                models.setText(BuildConfig.AUTO_TAG
                        ?"备份模型推荐标签（"+modelDetail+"）"
                        :"备份模型推荐标签（"+modelDetail+" · "+getString(R.string.backup_cache_disabled)+"）");
                String indexDetail=LocaleFormat.fileSize(this,stats.imageSearchDbBytes)+" · "+LocaleFormat.integer(this,stats.imageSearchCount)+" 项";
                index.setText(BuildConfig.IMAGE_SEARCH
                        ?"备份以图搜图索引（"+indexDetail+"）"
                        :"备份以图搜图索引（"+indexDetail+" · "+getString(R.string.backup_cache_disabled)+"）");
            });
        });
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
            restore(selected,migration);
        });
    }

    private void restore(Uri selected,boolean migration){
        TaskUi.result(this,"还原图库",
                progress->LibraryBackup.restoreFromArchive(this,selected,migration,progress),backup->{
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
        });
    }
    void selectedBackup(Uri uri){if("content".equals(uri.getScheme()))try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}restoreUri=uri.toString();restoreName=uri.getLastPathSegment();try(Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())restoreName=c.getString(0);}catch(Exception ignored){}try{StorageAccess.Ref ref=storage.resolved(new StorageAccess.Ref(uri,null));if(ref.file!=null)restoreName=ref.file.getAbsolutePath();else if("file".equals(uri.getScheme()))restoreName=uri.getPath();}catch(Exception ignored){}if(restoreName==null)restoreName="已选择备份文件";if(restoreDialog==null||!restoreDialog.isShowing())showRestore();restoreFileButton.setText(restoreName);}
    @Override public void onBackPressed(){if(backupPage)home();else super.onBackPressed();}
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
        out.putBundle("homePosition",homePosition);
        out.putBundle("backupPosition",backupPosition);
        out.putBoolean("backupThumbnails",backupThumbnails);out.putBoolean("backupModels",backupModels);out.putBoolean("backupIndex",backupIndex);out.putBoolean("backupPage",backupPage);out.putBoolean("restoreOpen",restoreOpen);out.putBoolean("restoreMigrate",restoreMigrate);out.putString("restoreUri",restoreUri);out.putString("restoreName",restoreName);super.onSaveInstanceState(out);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==FilePermissionUi.REQUEST){home();if(StorageAccess.allFilesAccess()){MetadataQueue.changed(this);Ui.toast(this,"统一授权已开启，可管理本机图片及标注文件");}else Ui.toast(this,"尚未开启统一文件授权");return;}
        if(result!=RESULT_OK||data==null)return;
        try{
            if(request==3)TaskUi.run(this,"导出备份",p->{LibraryBackup.export(this,data.getData(),new LibraryBackup.Options(backupThumbnails,backupModels,backupIndex),p);return "备份已导出；原图片和 XMP 不包含在包内，请另外保留。";},null);
            else if(request==4)selectedBackup(data.getData());

        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
}
