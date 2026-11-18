package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import org.json.*;
import java.util.*;

public class ToolsActivity extends BaseGalleryActivity {
    AppDatabase db;StorageAccess storage;LinearLayout body;boolean backupThumbnails,backupModels;boolean restoreOpen,restoreMigrate,backupPage;
    private boolean restoreModels=true,checkingModelBackup;
    private CheckBox restoreModelBox;String restoreUri,restoreName;AlertDialog restoreDialog;Button restoreFileButton;
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);storage=new StorageAccess(this);backupThumbnails=saved!=null&&saved.getBoolean("backupThumbnails");backupModels=saved!=null&&saved.getBoolean("backupModels");home();if(saved!=null){restoreMigrate=saved.getBoolean("restoreMigrate");restoreModels=saved.getBoolean("restoreModels",true);restoreUri=saved.getString("restoreUri");restoreName=saved.getString("restoreName");if(saved.getBoolean("backupPage"))backupHome();if(saved.getBoolean("restoreOpen"))showRestore();}if(getIntent().getBooleanExtra("bookmarks",false))bookmarks();if(getIntent().hasExtra("resolveMetadata")){long id=getIntent().getLongExtra("resolveMetadata",0);Models.MediaItem m=db.getMedia(id);if(m!=null)resolve(id,m.name);}}
    void section(String text){if(body.getChildCount()>0)SettingsUi.divider(body);body.addView(SettingsUi.section(this,text));}
    void button(String text,String hint,Runnable action){body.addView(SettingsUi.row(this,text,hint,action));}
    void home(){backupPage=false;
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);page.addView(SettingsUi.toolbar(this,"设置"));
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,16));scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        section("图库与文件");
        button("统一文件授权",StorageAccess.allFilesAccess()?"已开启，可管理本机图片和 XMP":"允许管理本机图片和 XMP",()->FilePermissionUi.explain(this));
        button("排除、包含文件夹","设置图库显示的文件夹范围和点号排除规则",()->startActivity(new Intent(this,ExcludedFoldersActivity.class)));
        section("文件整理");
        button("查找完全相同的文件","校验文件内容并查看重复图片",this::duplicates);
        button("大文件（20MB 以上）","浏览占用空间较大的媒体文件",()->openFilter("large","大文件"));
        button("恢复未完成的文件操作","检查并恢复中断的移动、复制等操作",()->startActivity(new Intent(this,FileRecoveryActivity.class)));
        section("图库备份");button("备份和还原","图库数据库、可选缩略图和文件夹迁移",this::backupHome);
        section("显示与存储");
        String theme=getSharedPreferences("display",0).getString("theme","dark");
        button("主题","light".equals(theme)?"浅色":"system".equals(theme)?"跟随系统":"深色",()->new AlertDialog.Builder(this).setTitle("主题").setItems(new String[]{"深色","浅色","跟随系统"},(d,n)->{getSharedPreferences("display",0).edit().putString("theme",new String[]{"dark","light","system"}[n]).apply();recreate();}).show());
        button("清理缩略图缓存","释放缓存空间，缩略图会按需重新生成",()->{ThumbnailLoader.get(this).clearMemory();ThumbnailLoader.get(this).clearDisk();Ui.toast(this,"已清理，缩略图会按需重建");});
        section("帮助");button("APP 指南","操作用法、XMP 元数据、文件整理与备份规则",()->startActivity(new Intent(this,AppGuideActivity.class)));
        body.addView(SettingsUi.note(this,"次元相册 "+BuildConfig.VERSION_NAME+"\n标签、评分和收藏保存在同名 XMP；相册结构与规则使用图库备份。"));
        setContentView(page);SettingsUi.chrome(this,page);
    }
    void backupHome(){backupPage=true;
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);LinearLayout bar=SettingsUi.toolbar(this,"备份和还原");bar.getChildAt(0).setOnClickListener(v->home());page.addView(bar);
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        section("备份");button("备份","图库数据库、标签、标签组、相册、排序和显示设置；不含原媒体与 XMP",this::backupDialog);
        section("迁移");button("准备文件夹","在包含图片或视频的目录写入隐藏迁移记录",()->DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("准备文件夹").setMessage("在每个媒体目录写入 .AnimeShelf.ini，保留目录固定标识与全部历史路径，校验媒体内容。重复准备不会抹掉旧地址。先导出图库备份，再将这个隐藏文件、图片和 XMP 一起复制到新设备。新备份会带上内容校验信息。新设备还原时勾选文件夹迁移，无需选择父目录，程序自动查找。内容校验只用于准备和迁移，不拖慢日常扫描。支持目录换位置和根路径变化；文件名变化、文件缺失或同一目录有多个副本时不会猜测关联。此操作不搬移图片，也不改写 XMP。").setPositiveButton("确定",(d,n)->TaskUi.run(this,"准备文件夹",p->FolderMigration.prepare(this,p),null)).setNegativeButton("取消",null).show()));
        section("还原");button("还原","预览备份，选择是否根据隐藏文件迁移目录",()->showRestore());setContentView(page);SettingsUi.chrome(this,page);
    }
    void backupDialog(){
        LinearLayout form=TagUi.column(this);
        form.setPadding(Ui.dp(this,24),0,Ui.dp(this,24),0);
        EditText name=new EditText(this);
        name.setSingleLine(true);
        name.setText(new java.text.SimpleDateFormat("yyyy-MM-dd_HH_mm_ss",Locale.ROOT).format(new Date()));
        form.addView(name);
        CheckBox thumbs=new CheckBox(this);
        thumbs.setText("备份缩略图");thumbs.setChecked(backupThumbnails);form.addView(thumbs);
        CheckBox models=new CheckBox(this);
        if(BuildConfig.AUTO_TAG){
            models.setText("备份模型推荐标签数据");models.setChecked(backupModels);form.addView(models);
        }
        DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("备份")
                .setMessage("备份普通图库数据库与设置，不含原图片、视频、外部 XMP，以及加密保险箱。请在加密保险箱中单独导出 .vaultpack。")
                .setView(form).setPositiveButton("确定",(dialog,which)->{
                    backupThumbnails=thumbs.isChecked();backupModels=BuildConfig.AUTO_TAG&&models.isChecked();
                    String filename=name.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]","_");
                    if(filename.isEmpty())filename="次元相册-图库备份";
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                            .putExtra(Intent.EXTRA_TITLE,filename+".zip"),3);
                }).setNegativeButton("取消",null).show());
    }
    void showRestore(){
        if(restoreDialog!=null&&restoreDialog.isShowing())return;restoreOpen=true;
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(Ui.dp(this,24),Ui.dp(this,8),Ui.dp(this,24),0);restoreFileButton=Ui.button(this,restoreUri==null?"选择备份文件":restoreName);restoreFileButton.setBackgroundColor(getColor(R.color.surface2));restoreFileButton.setTextColor(getColor(R.color.accent));restoreFileButton.setAllCaps(false);restoreFileButton.setSingleLine(false);restoreFileButton.setOnClickListener(v->pick(4,"application/zip",false));form.addView(restoreFileButton,new LinearLayout.LayoutParams(-1,-2));
        CheckBox migrate=new CheckBox(this);migrate.setPadding(0,0,0,0);migrate.setMinHeight(0);migrate.setMinimumHeight(0);migrate.setButtonDrawable(new android.graphics.drawable.InsetDrawable(migrate.getButtonDrawable(),-Ui.dp(this,7),0,0,0));migrate.setText("执行文件夹迁移");migrate.setChecked(restoreMigrate);migrate.setOnCheckedChangeListener((button,value)->restoreMigrate=value);form.addView(migrate,new LinearLayout.LayoutParams(-1,Ui.dp(this,36)));TextView hint=Ui.muted(this,"还原整个图库数据库并自动备份当前数据。勾选迁移后自动查找目录记录；不包含原媒体和 XMP，未匹配项目保留为离线记录。");hint.setTextSize(12);hint.setPadding(0,Ui.dp(this,8),0,0);form.addView(hint);
        if(BuildConfig.AUTO_TAG){
            restoreModelBox=new CheckBox(this);
            restoreModelBox.setText("还原模型推荐标签数据");
            form.addView(restoreModelBox,new LinearLayout.LayoutParams(-1,-2));
        }
        restoreDialog=DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("还原").setView(form)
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
            if(checkingModelBackup)return;
            Uri selected=Uri.parse(restoreUri);
            boolean migration=restoreMigrate,models=BuildConfig.AUTO_TAG&&restoreModelBox.isChecked();
            restoreDialog.dismiss();
            restore(selected,migration,models);
        });
        checkModelBackup();
    }

    private void checkModelBackup(){
        if(!BuildConfig.AUTO_TAG||restoreModelBox==null)return;
        AlertDialog dialog=restoreDialog;
        CheckBox models=restoreModelBox;
        models.setOnCheckedChangeListener(null);
        models.setChecked(false);models.setEnabled(false);checkingModelBackup=restoreUri!=null;
        if(restoreUri==null){
            models.setText("还原模型推荐标签数据");
            return;
        }
        String selected=restoreUri;
        models.setText("正在检查备份中的模型数据…");
        dialog.getButton(-1).setEnabled(false);
        TaskUi.worker.execute(()->{
            boolean present=false;
            String message;
            try{
                present=ModelRecommendationArchive.advertised(this,Uri.parse(selected));
                message=present?"还原模型推荐标签数据":"此备份不含模型推荐标签数据";
            }catch(Exception error){message="无法读取备份信息";}
            boolean enabled=present;
            String label=message;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed()||restoreDialog!=dialog||!dialog.isShowing()
                        ||!selected.equals(restoreUri))return;
                checkingModelBackup=false;dialog.getButton(-1).setEnabled(true);
                models.setText(label);models.setChecked(enabled&&restoreModels);models.setEnabled(enabled);
                models.setOnCheckedChangeListener((button,checked)->restoreModels=checked);
            });
        });
    }

    private void restore(Uri selected,boolean migration,boolean models){
        TaskUi.result(this,"还原图库",progress->{
            FolderMigration.check(progress);
            JSONObject backup=LibraryBackup.inspect(this,selected,models);
            try{
                FolderMigration.check(progress);
                ScanService.stopForRestore(this);
                synchronized(SidecarManager.LOCK){
                    if(migration){
                        progress.set("正在自动查找迁移记录");
                        FolderMigration.applyAuto(this,backup,progress);
                    }
                    FolderMigration.check(progress);
                    progress.set("正在还原数据库");
                    LibraryBackup.restore(this,backup);
                }
                return backup;
            }finally{LibraryBackup.discardStage(this,backup);}
        },backup->{
            String result="图库数据库已还原。";
            if(migration)result+="\n匹配 "+backup.optInt("migrationMatched")+" 项，内容校验通过 "
                    +backup.optInt("migrationVerified")+" 项，未匹配 "+backup.optInt("migrationMissing")+" 项（保留离线记录）。";
            else result+="\n请扫描图库核对文件关联。";
            int unreadable=backup.optInt("migrationInvalid")+backup.optInt("migrationUnreadable");
            if(unreadable>0)result+="\n未读取的目录或异常记录："+unreadable+"，未匹配的记录仍保留。";
            if(backup.optBoolean("restoreModelRecommendations"))result+="\n已导入 "+backup.optInt("modelRecommendationCount")
                    +" 条模型推荐标签记录。媒体通过内容核对后即可查看。";
            new AlertDialog.Builder(this).setTitle("还原完成").setMessage(result).setPositiveButton("关闭",null).show();
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
        });
    }
    void selectedBackup(Uri uri){restoreModels=true;if("content".equals(uri.getScheme()))try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}restoreUri=uri.toString();restoreName=uri.getLastPathSegment();try(Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())restoreName=c.getString(0);}catch(Exception ignored){}try{StorageAccess.Ref ref=storage.resolved(new StorageAccess.Ref(uri,null));if(ref.file!=null)restoreName=ref.file.getAbsolutePath();else if("file".equals(uri.getScheme()))restoreName=uri.getPath();}catch(Exception ignored){}if(restoreName==null)restoreName="已选择备份文件";if(restoreDialog==null||!restoreDialog.isShowing())showRestore();restoreFileButton.setText(restoreName);checkModelBackup();}
    @Override public void onBackPressed(){if(backupPage)home();else super.onBackPressed();}
    void pick(int request,String mime,boolean many){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,many).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),request);}
    void openFilter(String filter,String title){LibraryQuery q=new LibraryQuery();q.filter=filter;open(q,title);}
    void open(LibraryQuery q,String title){Intent it=new Intent(this,GalleryActivity.class);it.putExtra("query",q.json());it.putExtra("title",title);if("folder".equals(q.mode)&&q.descendants)it.putExtra(GalleryActivity.NESTED_FOLDER,true);startActivity(it);}
    void resolve(long id,String name){MetadataConflict.show(this,id,name,()->{});}
    void bookmarks(){
        List<String[]> rows=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,spec FROM bookmarks",null)){while(q.moveToNext())rows.add(new String[]{q.getString(0),q.getString(1),q.getString(2)});}
        String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=rows.get(i)[1];
        new AlertDialog.Builder(this).setTitle("书签").setItems(names,(d,n)->open(LibraryQuery.parse(rows.get(n)[2]),rows.get(n)[1])).show();
    }
    void duplicates(){
        LibraryQuery query=new LibraryQuery();
        query.mode="duplicates";
        open(query,"完全相同的文件");
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("backupThumbnails",backupThumbnails);out.putBoolean("backupModels",backupModels);out.putBoolean("restoreModels",restoreModels);out.putBoolean("backupPage",backupPage);out.putBoolean("restoreOpen",restoreOpen);out.putBoolean("restoreMigrate",restoreMigrate);out.putString("restoreUri",restoreUri);out.putString("restoreName",restoreName);super.onSaveInstanceState(out);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==FilePermissionUi.REQUEST){home();if(StorageAccess.allFilesAccess()){MetadataQueue.changed(this);Ui.toast(this,"统一授权已开启，可管理本机图片及标注文件");}else Ui.toast(this,"尚未开启统一文件授权");return;}
        if(result!=RESULT_OK||data==null)return;
        try{
            if(request==3)TaskUi.run(this,"导出备份",p->{LibraryBackup.export(this,data.getData(),backupThumbnails,backupModels);return "备份已导出；原图片和 XMP 不包含在包内，请另外保留。";},null);
            else if(request==4)selectedBackup(data.getData());

        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
}
