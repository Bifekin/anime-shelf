package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class MetadataConflict {
    static void show(Activity activity,long id,String name,Runnable changed){
        AppDatabase db=AppDatabase.get(activity);
        TaskUi.load(activity,"比较元数据",()->compare(activity,db,id),comparison->{
            AlertDialog.Builder dialog=new AlertDialog.Builder(activity).setTitle(name).setMessage(comparison.message)
                    .setPositiveButton("采用图库数据",(d,n)->TaskUi.notice(activity,"保存元数据",
                            p->new SidecarManager(activity,db).exportById(id,true)
                                    ?"已保存元数据":"未保存，请查看状态中的原因",changed))
                    .setNegativeButton("转换旧文件名",(d,n)->TaskUi.run(activity,"转换 XMP",p->{
                        new SidecarManager(activity,db).convertLegacy(db.getMedia(id));
                        return "已转换为同名 .xmp";
                    },changed));
            if(comparison.available)dialog.setNeutralButton("采用外部数据",(d,n)->TaskUi.notice(activity,"读取元数据",
                    p->new SidecarManager(activity,db).acceptExternal(id,comparison.hash)
                            ?"已采用外部元数据":"已接受外部 XMP 删除并清除图库标注",changed));
            dialog.show();
        });
    }

    private static Comparison compare(Activity activity,AppDatabase db,long id)throws Exception{
        Models.MediaItem media=db.getMedia(id);
        if(media==null)throw new IOException("媒体已无法读取");
        List<String> tags=new ArrayList<>();
        for(Models.Tag tag:db.getTagsForMedia(id))tags.add(tag.name);
        String heading="当前图库\n标签："+(tags.isEmpty()?"无":String.join("、",tags))
                +"\n评分："+(media.rating==0?"未评分":media.rating+" 星")
                +"\n收藏："+(media.favorite?"是":"否")+"\n\n外部 XMP\n";
        SidecarManager manager=new SidecarManager(activity,db);
        try{
            StorageAccess.Ref ref=manager.findSidecar(media);
            if(ref==null)return new Comparison(heading+"文件不存在。采用外部数据将清除图库标签、评分和收藏。",null,true);
            byte[] raw=manager.access.read(ref,16*1024*1024);
            XmpCodec.Data data=XmpCodec.read(raw);
            String description="标签："+(!data.tagsPresent?"未提供":data.tags.isEmpty()?"无":String.join("、",data.tags))
                    +"\n评分："+(data.rating==null?"未提供":data.rating==0?"未评分":data.rating+" 星")
                    +"\n收藏："+(data.favorite==null?"未提供":data.favorite?"是":"否");
            return new Comparison(heading+description,StorageAccess.hash(raw),true);
        }catch(Exception unavailable){
            return new Comparison(heading+SidecarManager.message(unavailable),null,false);
        }
    }

    private static final class Comparison {
        final String message,hash;
        final boolean available;
        Comparison(String message,String hash,boolean available){
            this.message=message;this.hash=hash;this.available=available;
        }
    }
}
