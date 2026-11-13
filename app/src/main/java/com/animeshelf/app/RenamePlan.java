package com.animeshelf.app;
import android.content.Context;
import java.util.*;

public final class RenamePlan {
    public static final class Entry {long id;String before,after,uri,path,sourceProof;StorageAccess.Ref directory;boolean changed;}
    public final List<Entry> entries=new ArrayList<>();
    public static RenamePlan preview(Context c,List<Long> ids,RenameSpec spec)throws Exception{
        RenamePlan plan=new RenamePlan();FileOperations files=new FileOperations(c);AppDatabase db=files.db;StorageAccess storage=files.storage;
        Map<String,Set<String>> occupied=new HashMap<>();Set<String> seen=new HashSet<>();int index=0;
        for(long id:new LinkedHashSet<>(ids)){
            Models.MediaItem m=db.getMedia(id);if(m==null||m.offline)throw new Exception("图片不可访问，请重新扫描后预览");Entry row=new Entry();row.id=id;row.before=m.name;row.uri=m.uri;row.path=m.path;
            row.after=spec.name(m,index++);row.directory=storage.directory(m);row.changed=!row.after.equals(row.before);
            if(row.changed)row.sourceProof=files.sourceSnapshot(m).toString();
            String token=row.directory.token(),key=token+"|"+SidecarManager.baseName(row.after).toLowerCase(Locale.ROOT);if(!seen.add(key))throw new Exception("多个结果共享同一个主文件名，无法独立保存 XMP："+row.after);
            Set<String> names=occupied.get(token);if(names==null){names=new HashSet<>();for(String name:storage.list(row.directory).keySet())names.add(SidecarManager.baseName(name).toLowerCase(Locale.ROOT));occupied.put(token,names);}
            if(row.changed&&names.contains(SidecarManager.baseName(row.after).toLowerCase(Locale.ROOT)))throw new java.io.IOException("目标目录已有同名图片或 XMP："+row.after);plan.entries.add(row);
        }return plan;
    }
    public String execute(Context c,TaskUi.Progress progress)throws Exception{
        FileOperations files=new FileOperations(c);AppDatabase db=AppDatabase.get(c);int done=0,skipped=0;
        for(Entry row:entries){progress.check();if(!row.changed){skipped++;continue;}Models.MediaItem current=db.getMedia(row.id);
            if(current==null||!row.before.equals(current.name)||!Objects.equals(row.uri,current.uri))throw new Exception("预览后文件位置已经改变，请重新预览。已完成 "+done+" 张");
            progress.set((done+skipped+1)+" / "+entries.size()+" · "+row.before+" → "+row.after);files.requireSourceSnapshot(current,row.sourceProof);files.transfer(current,row.directory,row.after,true,false,progress);done++;
        }MetadataQueue.changed(c);return "已重命名 "+done+" 张；名称不变跳过 "+skipped+" 张";
    }
}
