package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SelectionActions {
    static final String[] LABELS={"复制","移动","设置自定义排序","添加到相册","保存元数据","还原磁盘上的元数据","设置为文件夹缩略图","详情","在文件夹中显示"};
    static String coverLabel(LibraryQuery q){if(q.ratingBucket>=0)return "设置为评级的缩略图";if("tag".equals(q.mode))return "设置为标签的缩略图";if("album".equals(q.mode)||"smart".equals(q.mode))return "设置为相册的缩略图";return "设置为文件夹的缩略图";}
    static PopupMenu show(Activity a,View anchor,List<Long> selection,LibraryQuery source,Runnable done){
        List<Long> ids=new ArrayList<>(selection);LibraryQuery q=LibraryQuery.parse(source.json());PopupMenu popup=new PopupMenu(a,anchor);
        if (BuildConfig.IMAGE_SEARCH) {
            Models.MediaItem image=ids.size()==1?new ImageSearchIndex(AppDatabase.get(a)).media(ids.get(0)):null;
            popup.getMenu().add(0,11,12,"以图搜图").setEnabled(image!=null).setOnMenuItemClickListener(item->{
                if (image==null) return false;
                a.startActivity(new Intent().setClassName(a,"com.animeshelf.app.ImageSearchActivity")
                        .putExtra("imageSearchSource",image.id).putExtra("imageSearchScope",q.json()));
                return true;
            });
        }
        if("smart".equals(q.mode)){
            int archived=TrashUi.archivedCount(AppDatabase.get(a),ids);
            if(archived>0){
                if(archived==ids.size()){
                    popup.getMenu().add("恢复所选图片").setOnMenuItemClickListener(item->{TrashUi.restore(a,ids);return true;});
                    popup.getMenu().add("永久删除所选图片").setOnMenuItemClickListener(item->{TrashUi.purge(a,ids);return true;});
                }
                popup.getMenu().add("详情").setOnMenuItemClickListener(item->{details(a,ids);return true;});
                popup.show();return popup;
            }
        }
        for(int i=0;i<LABELS.length;i++)if(i!=4)popup.getMenu().add(0,i,i<2?i:i+1,i==6?coverLabel(q):LABELS[i]).setEnabled(!ids.isEmpty()&&((i!=6&&i!=8)||ids.size()==1));
        popup.getMenu().add(0,9,2,"裁剪与旋转（另存）").setEnabled(ids.size()==1);
        if(!"offline".equals(q.filter)&&!"trash".equals(q.filter)&&!"videos".equals(q.filter)){
            popup.getMenu().add(0,10,11,"移入加密保险箱").setEnabled(!ids.isEmpty());
        }
        if(CategoryCovers.currentAction(q)==null)popup.getMenu().findItem(6).setEnabled(false);
        popup.setOnMenuItemClickListener(item->{int n=item.getItemId();AppDatabase db=AppDatabase.get(a);
            if(n==10)VaultActivity.fromGallery(a,ids);
            else if(n==9){a.startActivity(new Intent(a,EditorActivity.class).putExtra("id",ids.get(0)));}
            else if(n<2)FileActionUi.perform(a,ids,n==0?"copy":"move");
            else if(n==2)CustomOrder.show(a,q,ids,done);else if(n==3)AsyncBatch.album(a,ids,done);else if(n==4||n==5)metadata(a,ids,n==5,done);
            else if(n==6)CategoryCovers.current(a,q,ids.get(0),done);
            else if(n==7)details(a,ids);
            else if(n==8){Models.MediaItem m=db.getMedia(ids.get(0));if(m!=null){LibraryQuery folder=new LibraryQuery();folder.mode="folder";folder.folder=m.volume+"|"+FolderUtils.normalize(m.relativePath);a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",folder.json()).putExtra("title",m.relativePath));}}
            return true;
        });popup.show();return popup;
    }
    static void metadata(Activity a,List<Long> ids,boolean restore,Runnable done){
        if(!restore){Ui.confirm(a,"保存元数据","将所选图片的图库标注写入 XMP；外部冲突保留供核对。保存期间可离开页面，中断后可继续。",()->MetadataSave.start(a,ids,false));return;}
        Ui.confirm(a,restore?"还原磁盘上的元数据":"保存元数据",restore?"将以磁盘 XMP 中的标签、评分和收藏替换所选图片的图库标注。":"将所选图片的图库标注写入 XMP；外部冲突仍保留供核对。",()->TaskUi.result(a,restore?"还原元数据":"保存元数据",p->{
            AppDatabase db=AppDatabase.get(a);SidecarManager sidecar=new SidecarManager(a,db);int ok=0,processed=0;List<String> errors=new ArrayList<>();for(long id:ids){p.check();Models.MediaItem m=db.getMedia(id);boolean success=m!=null&&(restore?sidecar.importSidecar(m,true):sidecar.exportById(id));if(success)ok++;else if(errors.size()<10){String error="图片已变化或无法读取附带文件";try(Cursor c=db.getReadableDatabase().rawQuery("SELECT error FROM sidecar_jobs WHERE media_id=?",new String[]{""+id})){if(c.moveToFirst()&&!c.isNull(0))error=c.getString(0);}errors.add((m==null?"图片 "+id:m.name)+"："+error);}p.set("已处理 "+(++processed)+" / "+ids.size());}return "成功 "+ok+" / "+ids.size()+" 张"+(ok==ids.size()?"。":"；未完成 "+(ids.size()-ok)+" 张。\n\n"+String.join("\n",errors));
        },message->{done.run();new AlertDialog.Builder(a).setTitle(restore?"元数据还原结果":"元数据保存结果").setMessage(message).setPositiveButton("关闭",null).setNeutralButton("保存状态",(d,n)->a.startActivity(new Intent(a,MetadataStatusActivity.class))).show();}));
    }
    static void details(Activity a,List<Long> ids){if(ids.size()==1){MediaDetails.show(a,ids.get(0));return;}TaskUi.load(a,"详情",()->{AppDatabase db=AppDatabase.get(a);List<Models.MediaItem> rows=new ArrayList<>();for(long id:ids){Models.MediaItem m=db.getMedia(id);if(m!=null)rows.add(m);}return rows;},rows->{
        long size=0;for(Models.MediaItem m:rows)size+=m.size;String message="所选图片："+rows.size()+" 张\n总大小："+Ui.size(size);if(rows.size()==1){Models.MediaItem m=rows.get(0);message="文件："+m.name+"\n尺寸："+m.width+" × "+m.height+"\n大小："+Ui.size(m.size)+"\n修改时间："+Ui.date(m.dateModified)+"\n路径："+m.path+"\n评分："+m.rating+" · 收藏："+(m.favorite?"是":"否");}
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("详情").setMessage(message).setPositiveButton("关闭",null).show();TextView text=dialog.findViewById(android.R.id.message);if(text!=null){text.setLineSpacing(Ui.dp(a,3),1.08f);text.setTextIsSelectable(true);}
    });}
}
