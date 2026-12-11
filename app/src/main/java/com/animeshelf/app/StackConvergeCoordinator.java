package com.animeshelf.app;

import android.content.Context;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Resolves the planned move and its durable post-action against the current library. */
final class StackConvergeCoordinator {
    static final String TITLE="归入同目录并堆叠";

    record Directory(String key,StorageAccess.Ref ref,String label,List<Models.MediaItem> images) {
        long latest(){return images.stream().mapToLong(m->m.dateModified).max().orElse(0);}
    }

    record Plan(List<Long> ids,List<Directory> directories) {
        List<Long> movingTo(String key){
            return directories.stream().filter(dir->!dir.key.equals(key))
                    .flatMap(dir->dir.images.stream()).map(m->m.id).collect(java.util.stream.Collectors.toList());
        }
    }

    static Plan plan(Context context,List<Long> ids,LibraryQuery scope)throws Exception{
        if(scope!=null&&"hidden".equals(scope.filter))throw new IOException("隐藏媒体视图暂不支持跨目录汇聚");
        AppDatabase db=AppDatabase.get(context);
        StackRepository repo=new StackRepository(db);
        List<Models.MediaItem> rows=repo.selected(ids,scope);
        if(rows.size()<2)throw new IOException("请选择至少两张在线且有效的图片");
        long hidden=rows.stream().filter(m->m.hidden).count();
        if(hidden==rows.size())throw new IOException("隐藏媒体暂不支持跨目录汇聚");
        if(hidden>0)throw new IOException("隐藏媒体与普通媒体不能直接跨目录汇聚，请先统一隐藏状态");
        if(scope!=null&&scope.similarClusters()&&scope.id>0)
            repo.verifySimilarBoundary(db.getReadableDatabase(),rows,scope.id);
        StorageAccess storage=new StorageAccess(context);
        Map<String,Directory> dirs=new LinkedHashMap<>();
        for(Models.MediaItem row:rows){
            StorageAccess.Ref dir=storage.requireOrdinaryLocation(storage.directory(row),"不能汇聚到隐藏目录");
            String key=key(dir);
            dirs.computeIfAbsent(key,k->new Directory(k,dir,label(dir),new ArrayList<>())).images.add(row);
        }
        Comparator<Directory> byCount=Comparator.comparingInt((Directory d)->d.images.size()).reversed()
                .thenComparing(Directory::key);
        List<Directory> ordered=new ArrayList<>(dirs.values());
        Directory first=ordered.stream().min(Comparator.comparingLong(Directory::latest).reversed().thenComparing(byCount)).orElseThrow();
        ordered.sort(byCount);
        ordered.remove(first);
        ordered.add(0,first);
        return new Plan(rows.stream().map(m->m.id).collect(java.util.stream.Collectors.toList()),ordered);
    }

    static StorageAccess.Ref writable(StorageAccess storage,StorageAccess.Ref dest)throws Exception{
        StorageAccess.Ref dir=storage.requireOrdinaryLocation(dest,"不能汇聚到隐藏目录");
        if(dir.file!=null){
            if(!dir.file.isDirectory()||!dir.file.canWrite()||storage.requiresDirectoryGrant(dir.file))
                throw new StorageAccess.DirectoryAccessRequired();
        }else if(!storage.treeAccess(dir.uri,true))throw new StorageAccess.DirectoryAccessRequired();
        return dir;
    }

    static String submit(Context context,List<Long> ids,LibraryQuery scope,StorageAccess.Ref dest)throws Exception{
        synchronized(SidecarManager.LOCK){
            StorageAccess.Ref dir=writable(new StorageAccess(context),dest);
            Plan plan=plan(context,ids,scope);
            if(plan.ids.size()!=ids.size())throw new IOException("所选图片已变化，请刷新后重试");
            List<Long> moving=plan.movingTo(key(dir));
            if(moving.isEmpty())throw new IOException("图片已位于目标目录，请直接组成版本堆叠");
            List<Long> members=new ArrayList<>(plan.ids);
            members.sort(Long::compare);
            String post=new JSONObject().put("action","CONVERGE_STACK").put("ids",new JSONArray(members))
                    .put("directory",dir.token()).put("similarLeader",scope!=null&&scope.similarClusters()?scope.id:0).toString();
            return FileJobs.get(context).createConverge(moving,dir,post);
        }
    }

    static int finish(Context context,String post)throws Exception{
        JSONObject action=new JSONObject(post);
        if(!"CONVERGE_STACK".equals(action.getString("action")))throw new IOException("未知文件任务后置操作");
        JSONArray stored=action.getJSONArray("ids");
        List<Long> ids=new ArrayList<>(stored.length());
        for(int i=0;i<stored.length();i++)ids.add(stored.getLong(i));
        StorageAccess storage=new StorageAccess(context);
        String destination=key(storage.resolved(storage.fromToken(action.getString("directory"))));
        StackRepository repository=new StackRepository(AppDatabase.get(context));
        repository.reconcile();
        List<Models.MediaItem> ready=new ArrayList<>();
        for(Models.MediaItem row:repository.selected(ids,null)){
            if(row.hidden)continue;
            try{
                if(destination.equals(key(storage.resolved(storage.directory(row)))))ready.add(row);
            }catch(IOException|SecurityException inaccessible){
                // This member is no longer in an accessible target directory.
            }
        }
        if(ready.size()<2)return 0;
        List<Long> readyIds=ready.stream().map(m->m.id).collect(java.util.stream.Collectors.toList());
        long leader=action.optLong("similarLeader");
        long stack=leader>0?repository.groupSimilar(readyIds,leader):repository.group(readyIds,null);
        StackRepository.changed(context);
        return repository.groups(List.of(stack),null).get(0).images().size();
    }

    static String key(StorageAccess.Ref dir)throws IOException{
        if(dir.file!=null)return dir.file.getCanonicalPath();
        return dir.uri.getAuthority()+"/"+DocumentsContract.getDocumentId(dir.uri);
    }

    static String label(StorageAccess.Ref dir){
        if(dir.file!=null)return dir.file.getName().isEmpty()?dir.file.getPath():dir.file.getName();
        String name=DocumentsContract.getDocumentId(dir.uri);
        int split=Math.max(name.lastIndexOf('/'),name.lastIndexOf(':'));
        return split+1<name.length()?name.substring(split+1):name;
    }

    private StackConvergeCoordinator(){}
}
