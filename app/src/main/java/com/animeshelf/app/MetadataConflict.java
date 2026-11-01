package com.animeshelf.app;
import android.app.*;
import java.util.*;
final class MetadataConflict {
static void show(Activity a,long id,String name,Runnable changed){AppDatabase db=AppDatabase.get(a);StorageAccess storage=new StorageAccess(a);
        TaskUi.load(a,"比较元数据",()->{
            Models.MediaItem m=db.getMedia(id);List<String> tags=new ArrayList<>();for(Models.Tag tag:db.getTagsForMedia(id))tags.add(tag.name);StringBuilder s=new StringBuilder("当前图库\n标签：").append(tags.isEmpty()?"无":String.join("、",tags)).append("\n评分：").append(m.rating==0?"未评分":m.rating+" 星").append("\n收藏：").append(m.favorite?"是":"否").append("\n\n外部 XMP\n");
            try{
                StorageAccess.Ref dir=storage.directory(m);Map<String,StorageAccess.Ref> files=storage.list(dir);
                StorageAccess.Ref ref=StorageAccess.named(files,SidecarManager.baseName(m.name)+".xmp");if(ref==null)ref=StorageAccess.named(files,m.name+".xmp");
                if(ref==null)s.append("尚不存在");else{XmpCodec.Data x=XmpCodec.read(storage.read(ref,16*1024*1024));s.append("标签：").append(x.tags.isEmpty()?"无":String.join("、",x.tags)).append("\n评分：").append(x.rating==null?"未提供":x.rating==0?"未评分":x.rating+" 星").append("\n收藏：").append(x.favorite==null?"未提供":x.favorite?"是":"否");}
            }catch(Exception e){s.append(SidecarManager.message(e));}
            return s.toString();
        },comparison->new AlertDialog.Builder(a).setTitle(name).setMessage(comparison).setPositiveButton("采用图库数据",(d,n)->Ui.confirm(a,"确认保存","用当前图库的标签、评分和收藏替换 XMP 对应字段；其他字段保留。",()->TaskUi.run(a,"保存元数据",p->new SidecarManager(a,db).exportById(id,true)?"已保存":"未保存，请查看状态中的原因",changed)))
            .setNeutralButton("采用外部数据",(d,n)->Ui.confirm(a,"确认读取","用 XMP 中的数据替换图库对应标注。",()->TaskUi.run(a,"读取元数据",p->new SidecarManager(a,db).importSidecar(db.getMedia(id),true)?"已读取":"读取失败，请检查文件和目录授权",changed)))
            .setNegativeButton("转换旧文件名",(d,n)->TaskUi.run(a,"转换 XMP",p->{new SidecarManager(a,db).convertLegacy(db.getMedia(id));return "已转换为同名 .xmp";},changed)).show());
}
}
