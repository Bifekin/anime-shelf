package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import org.json.*;
import java.util.*;
import java.util.function.Consumer;

public final class BatchMenu {
    static void edit(Activity a,List<Long> ids,String title,LibraryOps.Edit action,Runnable done){
        TaskUi.run(a,title,p->{int n=new LibraryOps(a).edit(ids,title,action,p);MetadataQueue.changed(a);return "已保存 "+n+" 张到图库；请在更新元数据页写入文件。";},done);
    }
    public static void show(Activity a,List<Long> selection,Runnable done){
        show(a,selection,done,null);
    }
    public static void show(Activity a,List<Long> selection,Runnable done,LibraryQuery source){
        List<Long> ids=new ArrayList<>(selection);if(ids.isEmpty()){Ui.toast(a,"请先选择图片；长按选择按钮可跨页全选");return;}
        String[] items={"添加标签","移除标签","设置评分","收藏","取消收藏","应用标签模板","移动／复制／批量重命名","移入回收站","恢复回收站中的文件","分享","元数据：采用图库并写入","元数据：采用外部文件"};
        String cover=ids.size()==1?CategoryCovers.currentAction(source):null;MenuUi.Entry[] rows=new MenuUi.Entry[items.length+(cover==null?0:1)];String[] icons={"tag","tag","star","star","star","tag","folder","trash","restore","share","file","file"};
        for(int i=0;i<items.length;i++){String group=i<6?"标注与收藏":i<9?"文件整理":i==9?"分享":"元数据";String hint=i==6?"图片与标注文件一起处理":i==7?"可从回收站恢复":i==10?"用图库标注更新 XMP":i==11?"读取 XMP 中的标注":"";rows[i]=i==7?MenuUi.danger(items[i],icons[i],hint,group):MenuUi.entry(items[i],icons[i],hint,group);}
        if(cover!=null)rows[items.length]=MenuUi.entry(cover,"grid","使用选中的这张图片","分类封面");
        MenuUi.show(a,"图片操作","已选择 "+ids.size()+" 张图片",rows,n->{
            AppDatabase db=AppDatabase.get(a);
            if(n==12){CategoryCovers.current(a,source,ids.get(0),done);return;}
            if(n==0||n==1)TagEditorActivity.open(a,ids,0,n==1);
            if(n==2)new AlertDialog.Builder(a).setTitle("评分").setItems(new String[]{"未评分","1 星","2 星","3 星","4 星","5 星"},(v,r)->edit(a,ids,"设置评分",id->db.setRating(id,r),done)).show();
            if(n==3||n==4)edit(a,ids,n==3?"收藏":"取消收藏",id->db.setFavorite(id,n==3),done);
            if(n==5)template(a,ids,done);
            if(n==6){String token=SelectionStore.save(a,ids);Intent it=new Intent(a,FileTaskActivity.class);it.putExtra("selection",token);a.startActivity(it);}
            if(n==7)TrashUi.confirm(a,ids);
            if(n==8)TaskUi.load(a,"记录恢复任务",()->FileJobs.get(a).create("RESTORE",ids,null),id->FileJobsActivity.open(a,id,true));
            if(n==9){
                if(ids.size()>200){Ui.toast(a,"单次分享最多 200 张，请减少选择");return;}
                ArrayList<android.net.Uri> uris=new ArrayList<>();for(long id:ids)uris.add(ShareProvider.shareUri(db.getMedia(id)));
                Intent share=new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if(!uris.isEmpty()){ClipData clip=ClipData.newRawUri("图片",uris.get(0));for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));share.setClipData(clip);}
                try{a.startActivity(Intent.createChooser(share,"分享图片"));}catch(Exception e){Ui.toast(a,"没有可接收的应用");}
            }
            if(n==10||n==11)Ui.confirm(a,"批量元数据处理",n==10?"将按当前图库的标签、评分和收藏写入所选图片的 XMP；损坏、归属不明的文件仍会停止处理。":"将采用所选图片旁边 XMP 中的标签、评分和收藏替换图库标注。",()->TaskUi.run(a,"批量元数据处理",p->{
                SidecarManager sidecar=new SidecarManager(a,db);int doneCount=0,failed=0;
                for(long id:ids){p.check();if(n==10?sidecar.exportById(id,true):sidecar.importSidecar(db.getMedia(id),true))doneCount++;else failed++;p.set("已处理 "+(doneCount+failed)+" / "+ids.size());}
                return "成功 "+doneCount+" 张；未处理 "+failed+" 张，原因见保存状态。";
            },done));
        });
    }
    public static void template(Activity a,List<Long> ids,Runnable done){
        List<String> names=new ArrayList<>(),json=new ArrayList<>();
        try(Cursor q=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT name,tags FROM templates ORDER BY name",null)){while(q.moveToNext()){names.add(q.getString(0));json.add(q.getString(1));}}
        if(names.isEmpty()){Ui.toast(a,"请先到工具中新建标签模板");return;}
        new AlertDialog.Builder(a).setTitle("选择标签模板").setItems(names.toArray(new String[0]),(d,i)->{
            try{JSONArray tags=new JSONArray(json.get(i));edit(a,ids,"应用模板："+names.get(i),id->{for(int n=0;n<tags.length();n++)AppDatabase.get(a).addTagToMedia(id,new LibraryOps(a).resolveTag(tags.getString(n)),"MANUAL",1);},done);}
            catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
        }).show();
    }
    public static void showQuery(Activity a,LibraryQuery q,Runnable reload){
        List<String> labels=new ArrayList<>(Arrays.asList("显示与排序","对全部结果批量操作","加入书签"));
        if("folder".equals(q.mode))labels.add(q.descendants?"只看本目录":"包含子目录");
        if("album".equals(q.mode)){labels.add("从本相册移除图片");labels.add("调整相册内顺序");}
        new AlertDialog.Builder(a).setTitle("当前视图").setItems(labels.toArray(new String[0]),(d,n)->{
            if(n==0)DisplayOptions.show(a,reload);
            if(n==1)TaskUi.load(a,"读取选择",()->q.ids(AppDatabase.get(a)),ids->show(a,ids,reload));
            if(n==2)Ui.input(a,"加入书签","书签名称","",name->{if(name.isEmpty())return;ContentValues v=new ContentValues();v.put("name",name);v.put("spec",q.json());AppDatabase.get(a).getWritableDatabase().insert("bookmarks",null,v);});
            if(n>=3&&"folder".equals(q.mode)){
                q.descendants=!q.descendants;Intent it=new Intent(a,GalleryActivity.class);it.putExtra("query",q.json());it.putExtra("title","文件夹");a.startActivity(it);a.finish();
            }else if(n==3&&"album".equals(q.mode))TagAndAlbumTools.removeFromAlbum(a,q.id,reload);
            else if(n==4&&"album".equals(q.mode))TagAndAlbumTools.reorder(a,q.id,reload);
        }).show();
    }
}
