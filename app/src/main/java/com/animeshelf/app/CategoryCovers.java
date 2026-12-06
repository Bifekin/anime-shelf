package com.animeshelf.app;

import android.app.*;
import android.content.ContentValues;
import android.database.Cursor;
import java.util.*;

/** Cover references are library data; changing them never writes or copies image files. */
final class CategoryCovers {
    static final int COVER_BATCH_SIZE = 16;
    private static final int WINDOW_SQL_CHUNK = 64;

    static String folderSortKey(android.content.Context context, AppDatabase db) {
        LibraryQuery sample = new LibraryQuery();
        DisplayOptions.apply(context, sample);
        return sample.sort + ":" + (sample.isAscending() ? "1" : "0")
                + ("name".equals(sample.sort) ? ":" + sample.grouping + ":" + sample.namePrefixChars : "");
    }

    static String first(android.content.Context context,AppDatabase db,LibraryQuery q){
        DisplayOptions.apply(context,q);
        SmartRule.Sql where=q.where(db);
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.uri FROM "+q.from()+" WHERE "+where.where
                +" ORDER BY "+q.order()+" LIMIT 1",where.args.toArray(new String[0]))){
            return rows.moveToFirst()?rows.getString(0):null;
        }
    }
    static LibraryQuery folderMedia(String key){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;return q;}
    static LibraryQuery folderQuery(String key){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;q.descendants=false;q.filter="images";return q;}
    static boolean available(AppDatabase db,long media){try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE id=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",new String[]{""+media})){return c.moveToFirst();}}
    static void folder(AppDatabase db,String key,long media){
        if(key==null||!key.contains("|"))throw new IllegalArgumentException("文件夹位置无效");
        android.database.sqlite.SQLiteDatabase wdb=db.getWritableDatabase();
        if(media==0){
            wdb.delete("folder_covers","folder=?",new String[]{key});
            FolderStatsCache.onManualCoverChanged(db,key,null);
            LibrarySchema.bumpLibraryRevision(wdb);
            return;
        }
        LibraryQuery q=folderQuery(key);SmartRule.Sql where=q.where();List<String> args=new ArrayList<>(where.args);args.add(""+media);
        String coverUri;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT m.uri FROM media m WHERE "+where.where+" AND m.id=?",args.toArray(new String[0]))){
            if(!c.moveToFirst())throw new IllegalArgumentException("请选择此文件夹直属的可用图片");
            coverUri=c.getString(0);
        }
        ContentValues values=new ContentValues();values.put("folder",key);values.put("media_id",media);
        wdb.insertWithOnConflict("folder_covers",null,values,android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE);
        FolderStatsCache.onManualCoverChanged(db,key,coverUri);
        LibrarySchema.bumpLibraryRevision(wdb);
    }
    static void album(AppDatabase db,long album,long media){
        if(db.getAlbum(album)==null)throw new IllegalArgumentException("相册已不存在");
        if(media!=0&&!available(db,media))throw new IllegalArgumentException("封面图片不可用，请重新选择");
        ContentValues v=new ContentValues();v.put("cover_media_id",media);db.getWritableDatabase().update("albums",v,"id=?",new String[]{""+album});
    }
    static void applyFolders(AppDatabase db,Map<String,Models.FolderNode> nodes){
        if(nodes==null||nodes.isEmpty())return;
        if(nodes.size()<=200){
            applyFoldersScoped(db,nodes);
            return;
        }
        String sql="SELECT c.folder,m.uri,m.volume,m.folder_key,m.relative_path FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0";
        try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){while(c.moveToNext()){
            String key=c.getString(0);Models.FolderNode node=nodes.get(key);if(node==null)continue;
            if(matchesFolderCoverRow(key,c.getString(2),c.getString(3),c.isNull(4)?null:c.getString(4)))node.coverUri=c.getString(1);
        }}
    }
    private static void applyFoldersScoped(AppDatabase db,Map<String,Models.FolderNode> nodes){
        Map<String,String> manual=readManualFolderCoversScoped(db,nodes.keySet());
        for(Map.Entry<String,String> entry:manual.entrySet()){
            Models.FolderNode node=nodes.get(entry.getKey());
            if(node!=null)node.coverUri=entry.getValue();
        }
    }
    private static Map<String,String> readManualFolderCoversScoped(AppDatabase db,Collection<String> folderKeys){
        Map<String,String> manual=new LinkedHashMap<>();
        if(folderKeys==null||folderKeys.isEmpty())return manual;
        List<String> keys=new ArrayList<>(folderKeys);
        for(int start=0;start<keys.size();start+=200){
            List<String> chunk=keys.subList(start,Math.min(start+200,keys.size()));
            String sql="SELECT c.folder,m.uri,m.volume,m.folder_key,m.relative_path FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id"
                    +" WHERE c.folder IN ("+BulkMetadataEdit.marks(chunk.size())+")"
                    +" AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.is_video=0";
            try(Cursor c=db.getReadableDatabase().rawQuery(sql,chunk.toArray(new String[0]))){
                while(c.moveToNext()){
                    String key=c.getString(0);
                    if(matchesFolderCoverRow(key,c.getString(2),c.getString(3),c.isNull(4)?null:c.getString(4))){
                        String uri=c.getString(1);
                        if(uri!=null)manual.put(key,uri);
                    }
                }
            }
        }
        return manual;
    }
    private static boolean matchesFolderCoverRow(String key,String volume,String folderKey,String relativePath){
        int split=key.indexOf('|');
        if(split<0)return false;
        String path=key.substring(split+1);
        return key.substring(0,split).equalsIgnoreCase(volume)
                &&(path.isEmpty()?(relativePath==null||relativePath.isEmpty())
                :(path.equals(folderKey)&&relativePath!=null&&!relativePath.isEmpty()));
    }

    static String scopedBatchWindowSql(String order,int folderKeyCount){
        return "SELECT LOWER(m.volume),CASE WHEN COALESCE(m.relative_path,'')='' THEN '' ELSE m.folder_key END,m.uri FROM ("
                +"SELECT m.volume,m.relative_path,m.folder_key,m.uri,"
                +"ROW_NUMBER() OVER (PARTITION BY LOWER(m.volume),CASE WHEN COALESCE(m.relative_path,'')='' THEN '' ELSE m.folder_key END ORDER BY "+order+") AS rn "
                +"FROM media m INDEXED BY idx_media_folder_lookup "
                +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 "
                +"AND m.volume=? COLLATE NOCASE "
                +"AND m.folder_key IN ("+BulkMetadataEdit.marks(folderKeyCount)+") "
                +"AND COALESCE(m.relative_path,'')<>''"
                +") m WHERE rn=1";
    }

    static String scopedSingleFolderSql(String order){
        return "SELECT m.uri FROM media m INDEXED BY idx_media_folder_lookup "
                +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 "
                +"AND m.volume=? COLLATE NOCASE "
                +"AND m.folder_key=? "
                +"AND COALESCE(m.relative_path,'')<>'' "
                +"ORDER BY "+order+" LIMIT 1";
    }

    static Map<String,String> resolveFolderCoversBatch(
            android.content.Context context,
            AppDatabase db,
            List<Models.FolderNode> targets,
            String sortKey){
        return resolveFolderCoversBatch(context,db,targets,sortKey,true);
    }

    static Map<String,String> resolveFolderCoversBatch(
            android.content.Context context,
            AppDatabase db,
            List<Models.FolderNode> targets,
            String sortKey,
            boolean inheritPureParents){
        if(targets==null||targets.isEmpty())return Collections.emptyMap();

        android.database.sqlite.SQLiteDatabase sql=db.getReadableDatabase();
        long revBefore=LibrarySchema.readLibraryRevision(sql);
        LibraryQuery sample=new LibraryQuery();
        DisplayOptions.apply(context,sample);
        String effectiveSortKey=(sortKey!=null&&!sortKey.isEmpty())?sortKey:folderSortKey(context,db);

        Map<String,Models.FolderNode> workByPath=new LinkedHashMap<>();
        Map<String,List<Models.FolderNode>> pureParentsByLeaf=new HashMap<>();
        Map<String,String> resolvedForCallers=new LinkedHashMap<>();
        for(int i=0,n=targets.size();i<n;i++){
            Models.FolderNode node=targets.get(i);
            if(node==null||node.path==null||!node.path.contains("|")||node.coverUri!=null)continue;
            if(node.directCount>0||node.path.endsWith("|")){
                workByPath.putIfAbsent(node.path,node);
            }else if(inheritPureParents&&node.totalCount>0){
                Models.FolderNode leaf=FolderStatsCache.firstDirectDescendant(node);
                if(leaf!=null&&leaf.path!=null&&leaf.path.contains("|")){
                    if(leaf.coverUri!=null){
                        resolvedForCallers.put(node.path,leaf.coverUri);
                    }else{
                        workByPath.putIfAbsent(leaf.path,leaf);
                        pureParentsByLeaf.computeIfAbsent(leaf.path,k->new ArrayList<>()).add(node);
                    }
                }
            }
        }
        if(workByPath.isEmpty()){
            for(int i=0,n=targets.size();i<n;i++){
                Models.FolderNode node=targets.get(i);
                if(node!=null&&node.coverUri!=null)resolvedForCallers.putIfAbsent(node.path,node.coverUri);
            }
            return resolvedForCallers;
        }

        // 1. Batch manual overrides in folder_covers (never mutate caller-owned FolderNode instances)
        Map<String,String> resolvedByPath=readManualFolderCoversScoped(db,workByPath.keySet());
        Set<String> manualPaths=new HashSet<>(resolvedByPath.keySet());

        // 2. Partition remaining unresolved folders by volume for scoped idx_media_folder_lookup queries
        boolean standardOrder=!"custom".equals(sample.sort)&&!"manual".equals(sample.sort);
        boolean useWindow=standardOrder&&TagCatalog.supportsWindowFunctions(sql);
        Map<String,Map<String,List<Models.FolderNode>>> byVolume=new LinkedHashMap<>();
        List<Models.FolderNode> fallback=new ArrayList<>();
        for(Models.FolderNode node:workByPath.values()){
            if(resolvedByPath.containsKey(node.path))continue;
            int split=node.path.indexOf('|');
            String volume=node.path.substring(0,split);
            String folderKey=node.path.substring(split+1);
            if(!standardOrder||folderKey.isEmpty()||node.directCount<=0){
                fallback.add(node);
            }else if(useWindow){
                byVolume.computeIfAbsent(volume.toLowerCase(Locale.ROOT),k->new LinkedHashMap<>())
                        .computeIfAbsent(folderKey,k->new ArrayList<>()).add(node);
            }else{
                fallback.add(node);
            }
        }

        String order=sample.order();
        for(Map.Entry<String,Map<String,List<Models.FolderNode>>> volEntry:byVolume.entrySet()){
            String volumeLower=volEntry.getKey();
            Map<String,List<Models.FolderNode>> folderMap=volEntry.getValue();
            List<String> keys=new ArrayList<>(folderMap.keySet());
            for(int start=0;start<keys.size();start+=WINDOW_SQL_CHUNK){
                List<String> chunk=keys.subList(start,Math.min(start+WINDOW_SQL_CHUNK,keys.size()));
                String[] args=new String[chunk.size()+1];
                args[0]=volumeLower;
                for(int i=0;i<chunk.size();i++)args[i+1]=chunk.get(i);
                try(Cursor c=sql.rawQuery(scopedBatchWindowSql(order,chunk.size()),args)){
                    while(c.moveToNext()){
                        String fk=c.isNull(1)?"":c.getString(1);
                        String uri=c.getString(2);
                        if(uri==null)continue;
                        List<Models.FolderNode> matched=folderMap.get(fk);
                        if(matched!=null){
                            for(int j=0;j<matched.size();j++){
                                resolvedByPath.putIfAbsent(matched.get(j).path,uri);
                            }
                        }
                    }
                }catch(Exception ignored){
                    for(int i=0;i<chunk.size();i++){
                        List<Models.FolderNode> matched=folderMap.get(chunk.get(i));
                        if(matched!=null)fallback.addAll(matched);
                    }
                }
            }
        }

        String singleSql=standardOrder?scopedSingleFolderSql(order):null;
        for(int i=0,n=fallback.size();i<n;i++){
            Models.FolderNode node=fallback.get(i);
            if(resolvedByPath.containsKey(node.path))continue;
            int split=node.path.indexOf('|');
            String volume=split>0?node.path.substring(0,split):"";
            String folderKey=split>0?node.path.substring(split+1):"";
            String uri=null;
            if(singleSql!=null&&!folderKey.isEmpty()&&node.directCount>0){
                try(Cursor c=sql.rawQuery(singleSql,new String[]{volume,folderKey})){
                    if(c.moveToFirst())uri=c.getString(0);
                }catch(Exception ignored){}
            }
            if(uri==null&&(node.directCount>0||node.path.endsWith("|"))){
                uri=first(context,db,folderMedia(node.path));
            }
            if(uri!=null)resolvedByPath.put(node.path,uri);
        }

        Map<String,String> leafCoversToCache=new HashMap<>();
        for(Models.FolderNode node:workByPath.values()){
            String uri=resolvedByPath.get(node.path);
            if(uri==null)continue;
            if(!manualPaths.contains(node.path)){
                leafCoversToCache.put(node.path,uri);
            }
            List<Models.FolderNode> parents=pureParentsByLeaf.get(node.path);
            if(parents!=null){
                for(int i=0;i<parents.size();i++){
                    Models.FolderNode parent=parents.get(i);
                    if(parent.coverUri==null){
                        resolvedForCallers.putIfAbsent(parent.path,uri);
                    }
                }
            }
        }
        for(int i=0,n=targets.size();i<n;i++){
            Models.FolderNode node=targets.get(i);
            if(node==null)continue;
            String uri=resolvedByPath.get(node.path);
            if(uri==null)uri=node.coverUri;
            if(uri!=null)resolvedForCallers.putIfAbsent(node.path,uri);
        }

        if(!leafCoversToCache.isEmpty()&&revBefore>=0){
            FolderStatsCache.recordResolvedCovers(db,leafCoversToCache,effectiveSortKey,revBefore);
        }
        return resolvedForCallers;
    }

    static void applyDefaultFolders(android.content.Context context,AppDatabase db,Map<String,Models.FolderNode> nodes){
        if(nodes==null||nodes.isEmpty())return;
        Map<String,String> resolved=resolveFolderCoversBatch(context,db,new ArrayList<>(nodes.values()),folderSortKey(context,db),false);
        for(Map.Entry<String,String> entry:resolved.entrySet()){
            Models.FolderNode node=nodes.get(entry.getKey());
            if(node!=null&&node.coverUri==null)node.coverUri=entry.getValue();
        }
    }
    static void folderMenu(Activity a,String key,String name,Runnable done){
        menu(a,name,folderQuery(key),id->folder(AppDatabase.get(a),key,id),done);
    }
    static void tagMenu(Activity a,Models.Tag tag,Runnable done){
        LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=tag.id;q.filter="images";
        menu(a,tag.name,q,id->TagCatalog.cover(AppDatabase.get(a),tag.id,id),done);
    }
    interface Save {void set(long id);}
    static void rating(AppDatabase db,int bucket,long media){if(bucket<0||bucket>5)throw new IllegalArgumentException("评级无效");if(media==0){db.getWritableDatabase().delete("library_settings","key=?",new String[]{"ratingCover:"+bucket});return;}try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE id=? AND rating=? AND deleted=0 AND excluded=0 AND offline=0 AND is_video=0",new String[]{""+media,""+bucket})){if(!c.moveToFirst())throw new IllegalArgumentException("请选择当前评级中的可用图片");}db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{"ratingCover:"+bucket,""+media});}
    static String ratingCover(AppDatabase db,int bucket){
        try(Cursor pinned=db.getReadableDatabase().rawQuery("SELECT m.uri FROM library_settings s JOIN media m "
                +"ON CAST(s.value AS INTEGER)=m.id WHERE s.key=? AND m.rating=? AND m.deleted=0 "
                +"AND m.offline=0 AND m.excluded=0 AND m.is_video=0",new String[]{"ratingCover:"+bucket,""+bucket})){
            if(pinned.moveToFirst())return pinned.getString(0);
        }
        return db.firstCover(RatingBrowser.query(bucket));
    }
    static String currentAction(LibraryQuery q){
        if(q==null||(!q.categoryCover&&!"folder".equals(q.mode))||"pending".equals(q.filter)||"trash".equals(q.filter)||"offline".equals(q.filter))return null;
        if(q.ratingBucket>=0&&q.ratingBucket<=5)return "设为当前评级缩略图";
        if("folder".equals(q.mode)&&q.folder.contains("|"))return "设为当前文件夹缩略图";
        if("tag".equals(q.mode)&&q.id>0)return "设为当前标签缩略图";
        if(("album".equals(q.mode)||"smart".equals(q.mode))&&q.id>0)return "设为当前相册缩略图";
        return null;
    }
    static void current(Activity a,LibraryQuery query,long media,Runnable done){
        if(currentAction(query)==null)return;
        apply(a,id->{AppDatabase db=AppDatabase.get(a);
            if(query.ratingBucket>=0)rating(db,query.ratingBucket,id);
            else if("folder".equals(query.mode))folder(db,query.folder,id);
            else if("tag".equals(query.mode))TagCatalog.cover(db,query.id,id);
            else album(db,query.id,id);
        },media,done);
    }
    static void menu(Activity a,String title,LibraryQuery query,Save save,Runnable done){
        new AlertDialog.Builder(a).setTitle(title+" · 缩略图").setItems(new String[]{"更换缩略图","恢复默认缩略图"},(d,n)->{
            if(n==0)MediaPicker.chooseCover(a,query,m->apply(a,save,m.id,done));
            else apply(a,save,0,done);
        }).setNegativeButton("取消",null).show();
    }
    static void apply(Activity a,Save save,long id,Runnable done){
        try{save.set(id);done.run();Ui.toast(a,id==0?"已恢复默认缩略图":"已更换缩略图");}
        catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
    }
}
