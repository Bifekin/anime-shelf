package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.widget.*;
import org.json.*;
import java.util.*;

public class ToolsActivity extends BaseGalleryActivity {
    AppDatabase db;StorageAccess storage;LinearLayout body;TextView scanLabel;
    final Handler progressHandler=new Handler(Looper.getMainLooper());
    final Runnable updateScan=new Runnable(){public void run(){if(scanLabel!=null)scanLabel.setText(ScanService.status);progressHandler.postDelayed(this,1000);}};
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);db=AppDatabase.get(this);storage=new StorageAccess(this);home();if(getIntent().getBooleanExtra("grant",false))tree(1);if(getIntent().getBooleanExtra("bookmarks",false))bookmarks();if(getIntent().hasExtra("resolveMetadata")){long id=getIntent().getLongExtra("resolveMetadata",0);Models.MediaItem m=db.getMedia(id);if(m!=null)resolve(id,m.name);}}
    @Override protected void onResume(){super.onResume();progressHandler.post(updateScan);}
    @Override protected void onPause(){progressHandler.removeCallbacks(updateScan);super.onPause();}
    void section(String s){TextView title=Ui.muted(this,s);title.setTextColor(getColor(R.color.accent));title.setTextSize(13);title.setPadding(Ui.dp(this,20),Ui.dp(this,24),Ui.dp(this,20),Ui.dp(this,8));body.addView(title);}
    void button(String text,Runnable action){
        String icon=text.contains("标签")||text.contains("标注")?"tag":text.contains("目录")||text.contains("文件夹")?"folder":text.contains("恢复")||text.contains("撤销")?"restore":text.contains("排序")?"sort":text.contains("主题")||text.contains("显示")?"grid":"file";
        String hint=text.equals("文件任务与未完成项目")?"查看进度，继续未完成项":text.equals("待保存与冲突处理")?"核对图库标注与文件保存状态":"";
        boolean danger=text.startsWith("永久清空")||text.equals("清理未使用标签");LinearLayout row=MenuUi.row(this,danger?MenuUi.danger(text,icon,hint,""):MenuUi.entry(text,icon,hint,""));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(Ui.dp(this,12),0,Ui.dp(this,12),Ui.dp(this,4));body.addView(row,lp);row.setOnClickListener(v->action.run());
    }
    void home(){
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);page.setBackgroundColor(getColor(R.color.ink));LinearLayout bar=new LinearLayout(this);bar.setGravity(android.view.Gravity.CENTER_VERTICAL);bar.setBackgroundColor(getColor(R.color.toolbar));Button back=Ui.button(this,"←");back.setBackgroundColor(android.graphics.Color.TRANSPARENT);back.setTextColor(android.graphics.Color.WHITE);back.setTextSize(24);back.setContentDescription("返回");back.setOnClickListener(v->finish());bar.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,48),-1));TextView title=new TextView(this);title.setText("设置与工具");title.setTextSize(20);title.setTextColor(android.graphics.Color.WHITE);bar.addView(title);page.addView(bar,new LinearLayout.LayoutParams(-1,Ui.dp(this,56)));getWindow().setStatusBarColor(getColor(R.color.toolbar));ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(0,0,0,Ui.dp(this,24));scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));section("图库与保存");
        scanLabel=Ui.muted(this,ScanService.status);scanLabel.setPadding(Ui.dp(this,20),0,Ui.dp(this,20),Ui.dp(this,8));body.addView(scanLabel);
        button(StorageAccess.allFilesAccess()?"统一文件授权：已开启":"统一文件授权（推荐，一次覆盖本机图片）",()->FilePermissionUi.explain(this,()->tree(1)));
        button("仅授权上级文件夹（包含全部子目录）",()->tree(1));
        button("已授权目录",this::grants);
        button("后台扫描／继续扫描",()->{ScanService.begin(this);Ui.toast(this,"扫描已开始，可继续浏览图库");});
        button("暂停扫描",()->startService(new Intent(this,ScanService.class).setAction("pause")));
        button("待保存与冲突处理",this::pending);
        button("文件任务与未完成项目",()->startActivity(new Intent(this,FileJobsActivity.class)));
        button("保存全部未保存改动",()->MetadataSave.show(this,this::home));
        button("文件夹包含／排除",this::folderRules);
        section("辅助标注");
        button("导入附带数据文件",()->pick(2,"*/*",true));
        button("从目录批量导入附带数据",()->tree(8));
        button("最近导入预览",this::importPreview);
        button("已保存的导入配置",this::profiles);
        button("新建标签模板",this::newTemplate);
        button("标签模板管理",this::templates);
        button("新建文件名／目录标注规则",this::newRule);
        button("规则预览与建议",this::rules);
        button("待确认标签",()->startActivity(new Intent(this,SuggestionsActivity.class)));
        button("撤销最近一次标注操作",()->TaskUi.run(this,"撤销标注",p->{String s=new LibraryOps(this).undo(p);MetadataQueue.changed(this);return s;},null));
        section("分类与整理");
        button("标签、别名与合并",()->TagAndAlbumTools.tags(this));
        button("标签组管理",()->TagAndAlbumTools.groups(this));
        button("相册管理",()->TagAndAlbumTools.albums(this));
        button("清理未使用标签",this::cleanTags);
        button("书签",this::bookmarks);
        button("查找完全相同的文件",this::duplicates);
        button("大文件（20MB 以上）",()->openFilter("large","大文件"));
        button("回收站",()->openFilter("trash","回收站 · 长按选择后点击已选数量恢复"));
        button("永久清空回收站",this::emptyTrash);
        button("恢复未完成的文件操作",()->TaskUi.run(this,"恢复文件操作",p->"已恢复 "+new FileOperations(this).recover(p)+" 个操作",null));
        section("备份与显示");
        button("导出本地图库备份",()->{
            Intent it=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"次元相册-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmm",Locale.ROOT).format(new Date())+".zip");
            startActivityForResult(it,3);
        });
        button("预览并恢复备份",()->pick(4,"application/zip",false));
        button("显示与排序",()->DisplayOptions.show(this,()->{}));
        button("主题",()->new AlertDialog.Builder(this).setTitle("主题").setItems(new String[]{"深色","浅色","跟随系统"},(d,n)->{getSharedPreferences("display",0).edit().putString("theme",new String[]{"dark","light","system"}[n]).apply();recreate();}).show());
        button("清理缩略图缓存",()->{ThumbnailLoader.get(this).clearMemory();ThumbnailLoader.get(this).clearDisk();Ui.toast(this,"已清理，缩略图会按需重建");});
        body.addView(Ui.muted(this,"次元相册 "+BuildConfig.VERSION_NAME+" · 完全本地\n标签、评分和收藏随同目录 .xmp 保存；相册结构与规则请使用图库备份。\n没有授权时，未保存修改会保留在图库中。"));
        setContentView(page);Ui.blueChrome(this,page);
    }
    void tree(int request){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),request);}
    void pick(int request,String mime,boolean many){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(mime).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,many).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),request);}
    void openFilter(String filter,String title){LibraryQuery q=new LibraryQuery();q.filter=filter;open(q,title);}
    void open(LibraryQuery q,String title){Intent it=new Intent(this,GalleryActivity.class);it.putExtra("query",q.json());it.putExtra("title",title);startActivity(it);}
    void grants(){
        List<Uri> roots=storage.roots();String[] names=new String[roots.size()];for(int i=0;i<names.length;i++)names[i]=Uri.decode(roots.get(i).toString());
        new AlertDialog.Builder(this).setTitle("已授权目录 · 点击取消授权").setItems(names,(d,n)->Ui.confirm(this,"取消目录授权","图库标签会保留，相关 XMP 将暂时无法保存。",()->{
            getContentResolver().releasePersistableUriPermission(roots.get(n),Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);home();
        })).setNegativeButton("关闭",null).show();
    }
    void pending(){startActivity(new Intent(this,MetadataStatusActivity.class));}
    void resolve(long id,String name){
        TaskUi.load(this,"比较元数据",()->{
            Models.MediaItem m=db.getMedia(id);StringBuilder s=new StringBuilder("当前图库：\n").append(new LibraryOps(this).snapshot(id).toString()).append("\n\n外部 XMP：\n");
            try{
                StorageAccess.Ref dir=storage.directory(m);Map<String,StorageAccess.Ref> files=storage.list(dir);
                StorageAccess.Ref ref=StorageAccess.named(files,SidecarManager.baseName(m.name)+".xmp");if(ref==null)ref=StorageAccess.named(files,m.name+".xmp");
                if(ref==null)s.append("尚不存在");else{XmpCodec.Data x=XmpCodec.read(storage.read(ref,16*1024*1024));s.append("标签：").append(x.tags).append("\n评分：").append(x.rating).append("\n收藏：").append(x.favorite);}
            }catch(Exception e){s.append(SidecarManager.message(e));}
            return s.toString();
        },comparison->new AlertDialog.Builder(this).setTitle(name).setMessage(comparison).setPositiveButton("采用图库数据",(d,n)->Ui.confirm(this,"确认保存","用当前图库的标签、评分和收藏替换 XMP 对应字段；其他字段保留。",()->TaskUi.run(this,"保存元数据",p->new SidecarManager(this,db).exportById(id,true)?"已保存":"未保存，请查看状态中的原因",null)))
            .setNeutralButton("采用外部数据",(d,n)->Ui.confirm(this,"确认读取","用 XMP 中的数据替换图库对应标注。",()->TaskUi.run(this,"读取元数据",p->new SidecarManager(this,db).importSidecar(db.getMedia(id),true)?"已读取":"读取失败，请检查文件和目录授权",null)))
            .setNegativeButton("转换旧文件名",(d,n)->TaskUi.run(this,"转换 XMP",p->{new SidecarManager(this,db).convertLegacy(db.getMedia(id));return "已转换为同名 .xmp";},null)).show());
    }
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
    String setting(String key){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{key})){return c.moveToFirst()?c.getString(0):"";}}
    void mapping(List<Uri> uris){
        Uri first=null;for(Uri u:uris)if(SourceImporter.name(this,u).toLowerCase(Locale.ROOT).matches(".*\\.jsonl?$")){first=u;break;}
        if(first==null){JSONObject profile=new JSONObject();chooseSeparator(uris,profile);return;}
        Uri sample=first;
        TaskUi.load(this,"读取字段",()->new SourceImporter(this).sample(sample),object->{
            ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(24,8,24,8);scroll.addView(root);
            List<String> fieldNames=new ArrayList<>();fieldNames.add("不映射／自动配对");fieldNames.addAll(SourceImporter.fields(object));
            String[] keys={"tags","file","author","work","rating","favorite"};
            String[] labels={"标签字段","图片文件名或编号字段","作者字段（作为标签）","作品字段（作为标签）","评分字段（可选）","收藏字段（可选）"};Spinner[] spinners=new Spinner[keys.length];
            for(int i=0;i<keys.length;i++){
                root.addView(Ui.muted(this,labels[i]));Spinner s=new Spinner(this);s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,fieldNames));
                int index=fieldNames.indexOf(keys[i]);if(index>=0)s.setSelection(index);spinners[i]=s;root.addView(s);
            }
            EditText records=new EditText(this);records.setHint("记录列表路径（可选，例如 posts）");root.addView(records);
            EditText title=new EditText(this);title.setHint("保存为配置名称（可选）");root.addView(title);
            new AlertDialog.Builder(this).setTitle("数据字段映射").setView(scroll).setPositiveButton("继续",(d,n)->{
                JSONObject p=new JSONObject();
                try{
                    String listPath=records.getText().toString().trim();p.put("records",listPath);
                    for(int i=0;i<keys.length;i++){
                        String field=spinners[i].getSelectedItemPosition()==0?"":fieldNames.get(spinners[i].getSelectedItemPosition());
                        if(!listPath.isEmpty()&&field.startsWith(listPath+"[]."))field=field.substring(listPath.length()+3);
                        p.put(keys[i],field);
                    }
                    if(!title.getText().toString().trim().isEmpty())p.put("_profileName",title.getText().toString().trim());
                }catch(Exception ignored){}
                chooseSeparator(uris,p);
            }).setNegativeButton("取消",null).show();
        });
    }
    void chooseSeparator(List<Uri> uris,JSONObject profile){
        new AlertDialog.Builder(this).setTitle("文本标签分隔方式").setItems(new String[]{"每行一个标签（数组不拆分）","逗号分隔","空格分隔"},(d,n)->{
            try{profile.put("separator",new String[]{"line","comma","space"}[n]);String name=profile.optString("_profileName");
                if(!name.isEmpty())db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO import_profiles VALUES(?,?)",new Object[]{name,profile.toString()});
            }catch(Exception ignored){}
            TaskUi.run(this,"导入预览",p->new SourceImporter(this).stage(uris,profile,p),null);
        }).show();
    }
    void importPreview(){
        String job=setting("last_import");if(job.isEmpty()){Ui.toast(this,"还没有导入预览");return;}
        TaskUi.load(this,"读取预览",()->new SourceImporter(this).preview(job),preview->new AlertDialog.Builder(this).setTitle("导入预览").setMessage(preview)
            .setPositiveButton("加入待确认标签",(d,n)->TaskUi.run(this,"建立标签建议",p->new SourceImporter(this).apply(job,true,p),null))
            .setNeutralButton("直接应用元数据",(d,n)->Ui.confirm(this,"确认应用","追加导入标签，并采用已映射的评分和收藏。可撤销该次标注操作。",()->TaskUi.run(this,"应用导入数据",p->new SourceImporter(this).apply(job,false,p),null)))
            .setNegativeButton("关闭",null).show());
    }
    void profiles(){
        List<String> names=new ArrayList<>(),profiles=new ArrayList<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT name,config FROM import_profiles ORDER BY name",null)){while(q.moveToNext()){names.add(q.getString(0));profiles.add(q.getString(1));}}
        if(names.isEmpty()){Ui.toast(this,"在导入字段映射时填写配置名称即可保存");return;}
        new AlertDialog.Builder(this).setTitle("导入配置").setItems(names.toArray(new String[0]),(d,i)->{
            try{getSharedPreferences("import",0).edit().putString("selected",profiles.get(i)).apply();pick(9,"*/*",true);}catch(Exception e){Ui.toast(this,e.getMessage());}
        }).show();
    }
    void newTemplate(){
        Ui.input(this,"新建标签模板","模板名称","",name->{if(name.isEmpty())return;multiline("模板标签","每行一个标签",text->{
            LinkedHashSet<String> tags=new LinkedHashSet<>();try{SourceImporter.addTags(tags,text,"line");if(tags.isEmpty())return;
                db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO templates(name,tags) VALUES(?,?)",new Object[]{name,new JSONArray(tags).toString()});Ui.toast(this,"模板已保存");
            }catch(Exception e){Ui.toast(this,e.getMessage());}
        });});
    }
    interface TextResult{void accept(String s);}
    void multiline(String title,String hint,TextResult result){
        EditText input=new EditText(this);input.setMinLines(5);input.setHint(hint);input.setTextColor(getColor(R.color.text));
        new AlertDialog.Builder(this).setTitle(title).setView(input).setPositiveButton("保存",(d,n)->result.accept(input.getText().toString())).setNegativeButton("取消",null).show();
    }
    void templates(){
        List<String[]> rows=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,tags FROM templates ORDER BY name",null)){while(q.moveToNext())rows.add(new String[]{q.getString(0),q.getString(1),q.getString(2)});}
        String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=rows.get(i)[1];
        new AlertDialog.Builder(this).setTitle("标签模板").setItems(names,(d,i)->new AlertDialog.Builder(this).setTitle(rows.get(i)[1]).setMessage(rows.get(i)[2]).setPositiveButton("关闭",null)
            .setNeutralButton("删除",(x,n)->db.getWritableDatabase().delete("templates","id=?",new String[]{rows.get(i)[0]})).show()).setNegativeButton("关闭",null).show();
    }
    void newRule(){
        Ui.input(this,"标注规则","规则名称","",name->new AlertDialog.Builder(this).setTitle("匹配方式").setItems(new String[]{"文件名包含","目录及子目录"},(d,n)->
            Ui.input(this,"匹配内容",n==0?"例如角色名":"例如 Pictures/Anime","",pattern->multiline("添加哪些标签","每行一个标签",tags->{
                if(name.isEmpty()||pattern.isEmpty())return;db.getWritableDatabase().execSQL("INSERT INTO label_rules(name,field,pattern,tags) VALUES(?,?,?,?)",new Object[]{name,n==0?"name":"folder",pattern,tags});Ui.toast(this,"规则已保存，运行前会预览");
            }))).show());
    }
    void rules(){
        List<String[]> rows=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,field,pattern,tags FROM label_rules",null)){while(q.moveToNext())rows.add(new String[]{q.getString(0),q.getString(1),q.getString(2),q.getString(3),q.getString(4)});}
        String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=rows.get(i)[1];
        new AlertDialog.Builder(this).setTitle("标注规则").setItems(names,(d,i)->{
            String[] r=rows.get(i);LibraryQuery query=new LibraryQuery();SmartRule rule=new SmartRule();
            rule.conditions.add(new SmartRule.Condition("name".equals(r[2])?"name":"path","name".equals(r[2])?"contains":"startsWith","folder".equals(r[2])?FolderUtils.normalize(r[3])+"/":r[3]));
            query.mode="smart";query.rule=rule.toJson();
            TaskUi.load(this,"规则预览",()->query.count(db),count->new AlertDialog.Builder(this).setTitle("匹配 "+count+" 张").setMessage("建议标签：\n"+r[4])
                .setPositiveButton("加入待确认标签",(x,n)->TaskUi.run(this,"生成规则建议",p->{
                    LinkedHashSet<String> tags=new LinkedHashSet<>();SourceImporter.addTags(tags,r[4],"line");List<Long> ids=query.ids(db);int done=0;
                    for(long id:ids){p.check();for(String tag:tags)db.insertSuggestion(id,tag,1,"规则："+r[1]);if(++done%25==0)p.set(done+" / "+ids.size());}return "已处理 "+done+" 张";
                },null)).setNeutralButton("查看图片",(x,n)->open(query,r[1])).setNegativeButton("删除规则",(x,n)->Ui.confirm(this,"删除规则","已接受的标签会保留。",()->db.getWritableDatabase().delete("label_rules","id=?",new String[]{r[0]}))).show());
        }).show();
    }
    void bookmarks(){
        List<String[]> rows=new ArrayList<>();try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,spec FROM bookmarks",null)){while(q.moveToNext())rows.add(new String[]{q.getString(0),q.getString(1),q.getString(2)});}
        String[] names=new String[rows.size()];for(int i=0;i<names.length;i++)names[i]=rows.get(i)[1];
        new AlertDialog.Builder(this).setTitle("书签").setItems(names,(d,n)->open(LibraryQuery.parse(rows.get(n)[2]),rows.get(n)[1])).show();
    }
    void cleanTags(){
        List<Long> ids=new ArrayList<>();List<String> names=new ArrayList<>();Set<String> protectedTags=new HashSet<>();
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT tags FROM templates",null)){while(q.moveToNext())try{SourceImporter.addTags(protectedTags,new JSONArray(q.getString(0)),"line");}catch(Exception ignored){}}
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name FROM tags t WHERE NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.tag_id=t.id) AND NOT EXISTS(SELECT 1 FROM tags c WHERE c.parent_id=t.id) AND NOT EXISTS(SELECT 1 FROM tag_group_items gi WHERE gi.tag_id=t.id)",null)){
            while(q.moveToNext())if(!protectedTags.contains(q.getString(1))){ids.add(q.getLong(0));names.add(q.getString(1));}
        }
        Ui.confirm(this,"清理 "+ids.size()+" 个未使用标签",String.join("、",names.subList(0,Math.min(30,names.size()))),()->{for(long id:ids)db.deleteTag(id);Ui.toast(this,"已清理");});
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
    void emptyTrash(){
        TaskUi.load(this,"读取回收站",()->{LibraryQuery q=new LibraryQuery();q.filter="trash";return q.ids(db);},ids->TrashUi.purge(this,ids));
    }
    void collectData(Uri tree,String id,List<Uri> out,Set<String> visited,int depth)throws Exception{
        if(depth>64||!visited.add(id))return;
        Uri child=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        try(Cursor q=getContentResolver().query(child,new String[]{"document_id","_display_name","mime_type"},null,null,null)){
            if(q==null)return;while(q.moveToNext()){
                if(q.getString(1).equals(".animeshelf-trash"))continue;
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(2)))collectData(tree,q.getString(0),out,visited,depth+1);
                else if(q.getString(1).toLowerCase(Locale.ROOT).matches(".*\\.(jsonl?|txt|xmp)$"))out.add(DocumentsContract.buildDocumentUriUsingTree(tree,q.getString(0)));
            }
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==FilePermissionUi.REQUEST){home();if(StorageAccess.allFilesAccess()){MetadataQueue.changed(this);Ui.toast(this,"统一授权已开启，可管理本机图片及标注文件");}else Ui.toast(this,"尚未开启统一授权，仍可授权上级文件夹");return;}
        if(result!=RESULT_OK||data==null)return;
        try{
            if(request==1||request==8){
                storage.grant(data);MetadataQueue.changed(this);
                if(request==1){Ui.toast(this,"目录已授权，请扫描图库以读取元数据");home();}
                else TaskUi.load(this,"查找附带文件",()->{List<Uri> uris=new ArrayList<>();collectData(data.getData(),DocumentsContract.getTreeDocumentId(data.getData()),uris,new HashSet<>(),0);return uris;},this::mapping);
            }else if(request==2||request==9){
                List<Uri> uris=new ArrayList<>();if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());else uris.add(data.getData());
                for(Uri uri:uris)try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
                if(request==2)mapping(uris);
                else{JSONObject profile=new JSONObject(getSharedPreferences("import",0).getString("selected","{}"));TaskUi.run(this,"导入预览",p->new SourceImporter(this).stage(uris,profile,p),null);}
            }else if(request==3)TaskUi.run(this,"导出备份",p->{LibraryBackup.export(this,data.getData());return "备份已导出；原图片和 XMP 不包含在包内，请另外保留。";},null);
            else if(request==4)TaskUi.load(this,"检查备份",()->LibraryBackup.inspect(this,data.getData()),backup->{
                int count=backup.optInt("mediaCount");
                Ui.confirm(this,"恢复 "+count+" 条媒体记录","会替换当前图库组织数据，恢复前另存一份自动备份；不会覆盖原图片。恢复后请扫描并核对文件关联。",()->TaskUi.run(this,"恢复备份",p->{stopService(new Intent(this,ScanService.class));LibraryBackup.restore(this,backup);return "已恢复，请重新扫描以核对媒体文件；目录需要重新授权。";},null));
            });
        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));}
    }
}
