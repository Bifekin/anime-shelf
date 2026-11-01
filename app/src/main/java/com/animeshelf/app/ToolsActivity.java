package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.*;
import android.widget.*;
import org.json.*;
import java.util.*;

public class ToolsActivity extends BaseGalleryActivity {
    AppDatabase db;StorageAccess storage;LinearLayout body;boolean backupThumbnails;
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);storage=new StorageAccess(this);backupThumbnails=saved!=null&&saved.getBoolean("backupThumbnails");home();if(getIntent().getBooleanExtra("bookmarks",false))bookmarks();if(getIntent().hasExtra("resolveMetadata")){long id=getIntent().getLongExtra("resolveMetadata",0);Models.MediaItem m=db.getMedia(id);if(m!=null)resolve(id,m.name);}}
    void section(String text){body.addView(SettingsUi.section(this,text));}
    void button(String text,String hint,Runnable action){body.addView(SettingsUi.row(this,text,hint,action));SettingsUi.divider(body);}
    void home(){
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);page.addView(SettingsUi.toolbar(this,"设置"));
        ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,16));scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        section("图库与文件");
        button("统一文件授权",StorageAccess.allFilesAccess()?"已开启，可管理本机图片和 XMP":"允许管理本机图片和 XMP",()->FilePermissionUi.explain(this));
        button("待保存与冲突处理","元数据：查看未保存的改动，核对图库待保存元数据与外部xmp元数据冲突",this::pending);
        button("文件任务与未完成项目","查看文件整理进度，继续未完成任务",()->startActivity(new Intent(this,FileJobsActivity.class)));
        button("文件夹包含／排除","设置图库需要显示的文件夹范围",this::folderRules);
        section("文件整理");
        button("查找完全相同的文件","校验文件内容并查看重复图片",this::duplicates);
        button("大文件（20MB 以上）","浏览占用空间较大的媒体文件",()->openFilter("large","大文件"));
        button("恢复未完成的文件操作","检查并恢复中断的移动、复制等操作",()->TaskUi.run(this,"恢复文件操作",p->"已恢复 "+new FileOperations(this).recover(p)+" 个操作",null));
        section("图库备份");
        button("导出本地图库备份","图库数据、相册、标签组和设置；可选缩略图",()->{CheckBox thumbs=new CheckBox(this);thumbs.setText("包括缩略图缓存");thumbs.setChecked(backupThumbnails);new AlertDialog.Builder(this).setTitle("备份图库").setMessage("备份图库记录、标签、标签组、相册及排序设置，不包含原图片和 XMP。").setView(thumbs).setPositiveButton("继续",(d,n)->{backupThumbnails=thumbs.isChecked();Intent it=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"次元相册-图库备份.zip");startActivityForResult(it,3);}).setNegativeButton("取消",null).show();});
        button("预览并恢复备份","检查备份内容后恢复图库数据",()->pick(4,"application/zip",false));
        section("显示与存储");
        String theme=getSharedPreferences("display",0).getString("theme","dark");
        button("主题","light".equals(theme)?"浅色":"system".equals(theme)?"跟随系统":"深色",()->new AlertDialog.Builder(this).setTitle("主题").setItems(new String[]{"深色","浅色","跟随系统"},(d,n)->{getSharedPreferences("display",0).edit().putString("theme",new String[]{"dark","light","system"}[n]).apply();recreate();}).show());
        button("清理缩略图缓存","释放缓存空间，缩略图会按需重新生成",()->{ThumbnailLoader.get(this).clearMemory();ThumbnailLoader.get(this).clearDisk();Ui.toast(this,"已清理，缩略图会按需重建");});
        section("帮助");button("APP 指南","操作用法、XMP 元数据、文件整理与备份规则",()->startActivity(new Intent(this,AppGuideActivity.class)));
        body.addView(SettingsUi.note(this,"次元相册 "+BuildConfig.VERSION_NAME+"\n标签、评分和收藏保存在同名 XMP；相册结构与规则使用图库备份。"));
        setContentView(page);Ui.blueChrome(this,page);
    }
    void pick(int request,String mime,boolean many){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,many).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),request);}
    void openFilter(String filter,String title){LibraryQuery q=new LibraryQuery();q.filter=filter;open(q,title);}
    void open(LibraryQuery q,String title){Intent it=new Intent(this,GalleryActivity.class);it.putExtra("query",q.json());it.putExtra("title",title);startActivity(it);}
    void pending(){startActivity(new Intent(this,MetadataStatusActivity.class));}
    void resolve(long id,String name){MetadataConflict.show(this,id,name,()->{});}
    void folderRules(){
        String[] labels={"添加包含目录","添加排除目录","查看和移除规则"};
        new AlertDialog.Builder(this).setTitle("图库扫描范围").setItems(labels,(d,n)->{
            if(n<2){Ui.input(this,"目录范围","卷名（内部存储填 primary）","primary",volume->Ui.input(this,"目录范围","相对目录，例如 Pictures/Anime","",path->{
                if(path.isEmpty())return;db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO folder_rules(volume,path,mode) VALUES(?,?,?)",new Object[]{volume,FolderUtils.normalize(path),n==0?"include":"exclude"});reapplyFolderRules();
            }));}
            else{
                List<String[]> rules=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,volume,path,mode FROM folder_rules",null)){while(q.moveToNext())rules.add(new String[]{q.getString(0),q.getString(1),q.getString(2),q.getString(3)});}
                String[] text=new String[rules.size()];for(int i=0;i<text.length;i++)text[i]=("include".equals(rules.get(i)[3])?"包含 ":"排除 ")+rules.get(i)[1]+":"+rules.get(i)[2];
                new AlertDialog.Builder(this).setTitle("点击移除规则").setItems(text,(x,i)->{db.getWritableDatabase().delete("folder_rules","id=?",new String[]{rules.get(i)[0]});reapplyFolderRules();}).show();
            }
        }).show();
    }
    void reapplyFolderRules(){TaskUi.run(this,"更新图库范围",p->{long after=0;MediaScanner scanner=new MediaScanner(this,db);int count=0;while(true){
        List<Models.MediaItem> rows=db.rawMedia("SELECT * FROM media WHERE id>? ORDER BY id LIMIT 128",new String[]{""+after});if(rows.isEmpty())break;
        for(Models.MediaItem m:rows){p.check();scanner.applyFolderRules(m);after=m.id;count++;}
    }return "已更新 "+count+" 个媒体的显示范围";},null);}
    void bookmarks(){
        List<String[]> rows=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,spec FROM bookmarks",null)){while(q.moveToNext())rows.add(new String[]{q.getString(0),q.getString(1),q.getString(2)});}
        String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=rows.get(i)[1];
        new AlertDialog.Builder(this).setTitle("书签").setItems(names,(d,n)->open(LibraryQuery.parse(rows.get(n)[2]),rows.get(n)[1])).show();
    }
    void duplicates(){
        TaskUi.run(this,"查找完全相同文件",p->{
            int done=0;FileOperations files=new FileOperations(this);long after=0;
            while(true){
                List<Models.MediaItem> batch=db.rawMedia("SELECT * FROM media WHERE deleted=0 AND excluded=0 AND offline=0 AND hash IS NULL AND size IN(SELECT size FROM media WHERE deleted=0 GROUP BY size HAVING COUNT(*)>1) AND id>? ORDER BY id LIMIT 128",new String[]{""+after});
                if(batch.isEmpty())break;
                for(Models.MediaItem m:batch){p.check();after=m.id;p.set("正在校验 "+(++done)+" 个文件");try{
                    StorageAccess.Ref ref=m.uri.startsWith("file:")?new StorageAccess.Ref(null,new java.io.File(Uri.parse(m.uri).getPath())):new StorageAccess.Ref(Uri.parse(m.uri),null);
                    db.getWritableDatabase().execSQL("UPDATE media SET hash=? WHERE id=?",new Object[]{files.digest(ref),m.id});
                }catch(Exception ignored){}}
            }return "校验完成；点击“查看结果”浏览重复文件组。";
        },()->new AlertDialog.Builder(this).setTitle("重复文件").setPositiveButton("查看结果",(d,n)->duplicateGroups()).setNegativeButton("关闭",null).show());
    }
    void duplicateGroups(){
        List<String> hashes=new ArrayList<>(),labels=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT hash,COUNT(*),MIN(name) FROM media WHERE deleted=0 AND hash IS NOT NULL GROUP BY hash HAVING COUNT(*)>1 LIMIT 500",null)){
            while(q.moveToNext()){hashes.add(q.getString(0));labels.add(q.getString(2)+" · "+q.getInt(1)+" 张");}
        }
        new AlertDialog.Builder(this).setTitle("完全相同文件组（最多 500 组）").setItems(labels.toArray(new String[0]),(d,n)->{
            LibraryQuery q=new LibraryQuery();q.mode="duplicate";q.rule=hashes.get(n);
            new AlertDialog.Builder(this).setTitle(labels.get(n)).setPositiveButton("浏览并选择",(x,w)->open(q,"完全相同的文件"))
                .setNeutralButton("合并此组标签",(x,w)->TaskUi.run(this,"合并重复文件标签",p->{
                    List<Long> ids=q.ids(db);Set<String> tags=new LinkedHashSet<>();for(long id:ids)for(Models.Tag tag:db.getTagsForMedia(id))tags.add(tag.name);
                    new LibraryOps(this).edit(ids,"合并重复标签",id->{for(String tag:tags)db.addTagToMedia(id,tag,"MANUAL",1);},p);MetadataQueue.changed(this);return "标签已合并，各自评分与收藏保留";
                },null)).setNegativeButton("关闭",null).show();
        }).show();
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("backupThumbnails",backupThumbnails);super.onSaveInstanceState(out);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==FilePermissionUi.REQUEST){home();if(StorageAccess.allFilesAccess()){MetadataQueue.changed(this);Ui.toast(this,"统一授权已开启，可管理本机图片及标注文件");}else Ui.toast(this,"尚未开启统一文件授权");return;}
        if(result!=RESULT_OK||data==null)return;
        try{
            if(request==3)TaskUi.run(this,"导出备份",p->{LibraryBackup.export(this,data.getData(),backupThumbnails);return "备份已导出；原图片和 XMP 不包含在包内，请另外保留。";},null);
            else if(request==4)TaskUi.load(this,"检查备份",()->LibraryBackup.inspect(this,data.getData()),backup->{
                int count=backup.optInt("mediaCount");
                Ui.confirm(this,"恢复 "+count+" 条媒体记录","会替换图库记录、相册、标签组和设置，恢复前另存自动备份；不会覆盖原图片。缩略图数量："+backup.optInt("thumbnailCount")+"。恢复后请扫描核对文件关联。",()->TaskUi.run(this,"恢复备份",p->{stopService(new Intent(this,ScanService.class));LibraryBackup.restore(this,backup);return "已恢复，请重新扫描以核对媒体文件。";},null));
            });
        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
}
