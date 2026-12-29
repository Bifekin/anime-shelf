package com.animeshelf.app;

import android.app.*;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.*;

/** Cover references are library data; changing them never writes or copies image files. */
final class CategoryCovers {
    static final int COVER_BATCH_SIZE = 16;
    private static final int BATCH_SQL_CHUNK = 64;
    private static final String RATING_COVER_PREFIX = "ratingCover:";
    private static final String RATING_DEFAULT_COVER_PREFIX = "ratingDefaultCover:";
    static final String RATING_PIN_PREFIX = "ratingPin:";
    static final String MODEL_PIN_PREFIX = "modelPin:";
    static final String MODEL_COVER_PREFIX = "modelCover:";

    static final class RatingStat {
        final int rating;
        final int count;
        final String coverUri;

        RatingStat(int rating, int count, String coverUri) {
            this.rating = rating;
            this.count = count;
            this.coverUri = coverUri;
        }
    }

    static String folderSortKey(android.content.Context context, AppDatabase db) {
        return FolderStatsCache.STICKY_SORT_KEY;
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
    static LibraryQuery folderQuery(String key){LibraryQuery q=new LibraryQuery();q.mode="folder";q.folder=key;q.descendants=false;return q;}
    static boolean available(AppDatabase db,long media){
        return available(db,media,false);
    }

    private static boolean available(AppDatabase db,long media,boolean showHidden){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m WHERE m.id=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0"
                +(showHidden?"":" AND m.hidden=0")+HiddenSql.notPending("m"),new String[]{""+media})){
            return c.moveToFirst();
        }
    }
    static void folder(AppDatabase db,String key,long media){
        if(key==null||!key.contains("|"))throw new IllegalArgumentException("文件夹位置无效");
        SQLiteDatabase wdb=db.getWritableDatabase();
        if(media==0){
            wdb.delete("folder_covers","folder=?",new String[]{key});
            FolderStatsCache.onManualCoverChanged(db,key,0L,null);
            LibrarySchema.bumpLibraryRevision(wdb);
            return;
        }
        LibraryQuery q=folderQuery(key);SmartRule.Sql where=q.where();List<String> args=new ArrayList<>(where.args);args.add(""+media);
        String coverUri;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT m.uri FROM media m WHERE "+where.where+" AND m.id=? AND m.hidden=0",args.toArray(new String[0]))){
            if(!c.moveToFirst())throw new IllegalArgumentException("请选择此文件夹直属的可用媒体");
            coverUri=c.getString(0);
        }
        ContentValues values=new ContentValues();values.put("folder",key);values.put("media_id",media);
        wdb.insertWithOnConflict("folder_covers",null,values,SQLiteDatabase.CONFLICT_REPLACE);
        FolderStatsCache.onManualCoverChanged(db,key,media,coverUri);
        LibrarySchema.bumpLibraryRevision(wdb);
    }
    static void resetAlbum(SQLiteDatabase sql,long album){
        sql.execSQL("UPDATE albums SET cover_media_id=0 WHERE id=?",new Object[]{album});
        sql.delete("album_stats_cache","album_id=?",new String[]{Long.toString(album)});
    }
    static void album(AppDatabase db,long album,long media){
        AlbumOps.require(db,album);
        if(media!=0&&!available(db,media,HiddenPrefs.showHiddenInApp()))
            throw new IllegalArgumentException("封面媒体不可用，请重新选择");
        SQLiteDatabase wdb=db.getWritableDatabase();
        ContentValues v=new ContentValues();v.put("cover_media_id",media);
        wdb.beginTransaction();
        try{
            if(media==0)resetAlbum(wdb,album);
            else{
                wdb.update("albums",v,"id=?",new String[]{""+album});
                wdb.delete("album_stats_cache","album_id=?",new String[]{""+album});
            }
            wdb.setTransactionSuccessful();
        }finally{wdb.endTransaction();}
    }
    static void applyFolders(AppDatabase db,Map<String,Models.FolderNode> nodes){
        if(nodes==null||nodes.isEmpty())return;
        if(nodes.size()<=200){
            applyFoldersScoped(db,nodes);
            return;
        }
        String sql="SELECT c.folder,m.uri,m.volume,m.folder_key,m.relative_path FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m");
        try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){while(c.moveToNext()){
            String key=c.getString(0);Models.FolderNode node=nodes.get(key);if(node==null)continue;
            if(FolderStatsCache.matchesFolderRow(key,c.getString(2),c.getString(3),c.isNull(4)?null:c.getString(4)))node.coverUri=c.getString(1);
        }}
    }
    private static void applyFoldersScoped(AppDatabase db,Map<String,Models.FolderNode> nodes){
        Map<String,FolderStatsCache.ValidCover> manual=readManualFolderCoversScoped(db,nodes.keySet());
        for(Map.Entry<String,FolderStatsCache.ValidCover> entry:manual.entrySet()){
            Models.FolderNode node=nodes.get(entry.getKey());
            if(node!=null)node.coverUri=entry.getValue().uri;
        }
    }
    private static Map<String,FolderStatsCache.ValidCover> readManualFolderCoversScoped(AppDatabase db,Collection<String> folderKeys){
        Map<String,FolderStatsCache.ValidCover> manual=new LinkedHashMap<>();
        if(folderKeys==null||folderKeys.isEmpty())return manual;
        List<String> keys=new ArrayList<>(folderKeys);
        for(int start=0;start<keys.size();start+=200){
            List<String> chunk=keys.subList(start,Math.min(start+200,keys.size()));
            String sql="SELECT c.folder,m.id,m.uri,m.volume,m.folder_key,m.relative_path FROM folder_covers c CROSS JOIN media m ON m.id=c.media_id"
                    +" WHERE c.folder IN ("+BulkMetadataEdit.marks(chunk.size())+")"
                    +" AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m");
            try(Cursor c=db.getReadableDatabase().rawQuery(sql,chunk.toArray(new String[0]))){
                while(c.moveToNext()){
                    String key=c.getString(0);
                    String uri=c.getString(2);
                    if(uri!=null&&FolderStatsCache.matchesFolderRow(key,c.getString(3),c.getString(4),c.isNull(5)?null:c.getString(5))){
                        manual.put(key,new FolderStatsCache.ValidCover(c.getLong(1),uri));
                    }
                }
            }
        }
        return manual;
    }

    static String scopedBatchWindowSql(String order,int folderKeyCount){
        return "SELECT LOWER(m.volume),CASE WHEN COALESCE(m.relative_path,'')='' THEN '' ELSE m.folder_key END,m.uri FROM ("
                +"SELECT m.volume,m.relative_path,m.folder_key,m.uri,"
                +"ROW_NUMBER() OVER (PARTITION BY LOWER(m.volume),CASE WHEN COALESCE(m.relative_path,'')='' THEN '' ELSE m.folder_key END ORDER BY "+order+") AS rn "
                +"FROM media m INDEXED BY idx_media_folder_lookup "
                +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")+" "
                +"AND m.volume=? COLLATE NOCASE "
                +"AND m.folder_key IN ("+BulkMetadataEdit.marks(folderKeyCount)+") "
                +"AND COALESCE(m.relative_path,'')<>''"
                +") m WHERE rn=1";
    }

    static String scopedSingleFolderSql(String order){
        return "SELECT m.uri FROM media m INDEXED BY idx_media_folder_lookup "
                +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")+" "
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

        SQLiteDatabase sql=db.getReadableDatabase();
        long revBefore=CatalogRevision.folders(sql);
        String effectiveSortKey=FolderStatsCache.STICKY_SORT_KEY;

        recheckExistingCovers(sql,targets,inheritPureParents);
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

        // 1. Batch manual overrides in folder_covers
        Map<String,FolderStatsCache.ValidCover> manualMap=readManualFolderCoversScoped(db,workByPath.keySet());
        Map<String,String> resolvedByPath=new LinkedHashMap<>();
        Map<String,Long> resolvedIdsByPath=new LinkedHashMap<>();
        Set<String> manualPaths=new HashSet<>(manualMap.keySet());
        for(Map.Entry<String,FolderStatsCache.ValidCover> entry:manualMap.entrySet()){
            resolvedByPath.put(entry.getKey(),entry.getValue().uri);
            resolvedIdsByPath.put(entry.getKey(),entry.getValue().mediaId);
        }

        // 2. Surviving sticky covers in folder_stats_cache
        List<String> unresolvedPaths=new ArrayList<>();
        for(String path:workByPath.keySet()){
            if(!resolvedByPath.containsKey(path))unresolvedPaths.add(path);
        }
        if(!unresolvedPaths.isEmpty()){
            Map<String,FolderStatsCache.ValidCover> stickyMap=FolderStatsCache.readSurvivingStickyCoversForKeys(sql,unresolvedPaths);
            for(Map.Entry<String,FolderStatsCache.ValidCover> entry:stickyMap.entrySet()){
                resolvedByPath.putIfAbsent(entry.getKey(),entry.getValue().uri);
                resolvedIdsByPath.putIfAbsent(entry.getKey(),entry.getValue().mediaId);
            }
        }

        // 3. Fallback: GROUP BY LOWER(volume), folder_key using MAX(id) (no ROW_NUMBER() window sort)
        Map<String,Map<String,List<Models.FolderNode>>> byVolume=new LinkedHashMap<>();
        List<Models.FolderNode> fallback=new ArrayList<>();
        for(Models.FolderNode node:workByPath.values()){
            if(resolvedByPath.containsKey(node.path))continue;
            int split=node.path.indexOf('|');
            String volume=node.path.substring(0,split);
            String folderKey=node.path.substring(split+1);
            if(folderKey.isEmpty()||node.directCount<=0){
                fallback.add(node);
            }else{
                byVolume.computeIfAbsent(volume.toLowerCase(Locale.ROOT),k->new LinkedHashMap<>())
                        .computeIfAbsent(folderKey,k->new ArrayList<>()).add(node);
            }
        }

        for(Map.Entry<String,Map<String,List<Models.FolderNode>>> volEntry:byVolume.entrySet()){
            String volumeLower=volEntry.getKey();
            Map<String,List<Models.FolderNode>> folderMap=volEntry.getValue();
            List<String> keys=new ArrayList<>(folderMap.keySet());
            for(int start=0;start<keys.size();start+=BATCH_SQL_CHUNK){
                List<String> chunk=keys.subList(start,Math.min(start+BATCH_SQL_CHUNK,keys.size()));
                String[] args=new String[chunk.size()+1];
                args[0]=volumeLower;
                for(int i=0;i<chunk.size();i++)args[i+1]=chunk.get(i);
                String batchSql="SELECT agg.fk,agg.latest_id,ml.uri FROM ("
                        +"SELECT m.folder_key AS fk,MAX(m.id) AS latest_id "
                        +"FROM media m INDEXED BY idx_media_folder_lookup "
                        +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")+" "
                        +"AND m.volume=? COLLATE NOCASE "
                        +"AND m.folder_key IN ("+BulkMetadataEdit.marks(chunk.size())+") "
                        +"AND COALESCE(m.relative_path,'')<>'' "
                        +"GROUP BY LOWER(m.volume),m.folder_key"
                        +") agg JOIN media ml ON ml.id=agg.latest_id";
                try(Cursor c=sql.rawQuery(batchSql,args)){
                    while(c.moveToNext()){
                        String fk=c.isNull(0)?"":c.getString(0);
                        long mediaId=c.getLong(1);
                        String uri=c.getString(2);
                        if(uri==null||uri.isEmpty())continue;
                        List<Models.FolderNode> matched=folderMap.get(fk);
                        if(matched!=null){
                            for(int j=0;j<matched.size();j++){
                                String p=matched.get(j).path;
                                resolvedByPath.putIfAbsent(p,uri);
                                resolvedIdsByPath.putIfAbsent(p,mediaId);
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

        for(int i=0,n=fallback.size();i<n;i++){
            Models.FolderNode node=fallback.get(i);
            if(resolvedByPath.containsKey(node.path))continue;
            int split=node.path.indexOf('|');
            String volume=split>0?node.path.substring(0,split):"";
            String folderKey=split>0?node.path.substring(split+1):"";
            long mediaId=0L;
            String uri=null;
            if(folderKey.isEmpty()){
                if(node.directCount>0){
                    try(Cursor c=sql.rawQuery(
                            "SELECT m.id,m.uri FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")
                                    +" AND m.volume=? COLLATE NOCASE AND COALESCE(m.relative_path,'')=''"
                                    +" ORDER BY m.id DESC LIMIT 1",
                            new String[]{volume})){
                        if(c.moveToFirst()){mediaId=c.getLong(0);uri=c.getString(1);}
                    }catch(Exception ignored){}
                }
                if(node.directCount==0&&node.path.endsWith("|")){
                    try(Cursor c=sql.rawQuery(
                            "SELECT m.id,m.uri FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")
                                    +" AND m.volume=? COLLATE NOCASE ORDER BY m.id DESC LIMIT 1",
                            new String[]{volume})){
                        if(c.moveToFirst()){mediaId=c.getLong(0);uri=c.getString(1);}
                    }catch(Exception ignored){}
                }
            }else if(node.directCount>0){
                try(Cursor c=sql.rawQuery(
                        "SELECT m.id,m.uri FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m")
                                +" AND m.volume=? COLLATE NOCASE AND m.folder_key=? AND COALESCE(m.relative_path,'')<>''"
                                +" ORDER BY m.id DESC LIMIT 1",
                        new String[]{volume,folderKey})){
                    if(c.moveToFirst()){mediaId=c.getLong(0);uri=c.getString(1);}
                }catch(Exception ignored){}
            }
            if(uri!=null&&!uri.isEmpty()){
                resolvedByPath.put(node.path,uri);
                resolvedIdsByPath.put(node.path,mediaId);
            }
        }

        Map<String,String> leafCoversToCache=new HashMap<>();
        Map<String,Long> leafIdsToCache=new HashMap<>();
        for(Models.FolderNode node:workByPath.values()){
            String uri=resolvedByPath.get(node.path);
            if(uri==null)continue;
            if(!manualPaths.contains(node.path)){
                leafCoversToCache.put(node.path,uri);
                Long cid=resolvedIdsByPath.get(node.path);
                if(cid!=null&&cid>0L)leafIdsToCache.put(node.path,cid);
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
            FolderStatsCache.recordResolvedCovers(db,leafCoversToCache,leafIdsToCache,effectiveSortKey,revBefore);
        }
        return resolvedForCallers;
    }

    // Nodes can outlive the revision they were read from, including an inherited leaf.
    // Resolve only prefilled URIs in indexed batches, never one query per tile.
    private static void recheckExistingCovers(SQLiteDatabase sql,List<Models.FolderNode> targets,boolean inherit){
        Map<String,List<Models.FolderNode>> candidates=new HashMap<>();
        for(Models.FolderNode node:targets){
            if(node==null)continue;
            if(node.coverUri!=null)candidates.computeIfAbsent(node.coverUri,k->new ArrayList<>()).add(node);
            if(inherit&&node.directCount==0&&node.totalCount>0){
                var leaf=FolderStatsCache.firstDirectDescendant(node);
                if(leaf!=null&&leaf.coverUri!=null)candidates.computeIfAbsent(leaf.coverUri,k->new ArrayList<>()).add(leaf);
            }
        }
        if(candidates.isEmpty())return;
        List<String> uris=new ArrayList<>(candidates.keySet());
        for(int i=0;i<uris.size();i+=200){
            List<String> chunk=uris.subList(i,Math.min(i+200,uris.size()));
            String query=existingCoverSql(chunk.size());
            try(Cursor c=sql.rawQuery(query,chunk.toArray(new String[0]))){
                while(c.moveToNext())candidates.remove(c.getString(0));
            }
        }
        candidates.forEach((uri,nodes)->{
            for(var node:nodes)if(uri.equals(node.coverUri))node.coverUri=null;
        });
    }

    // Keep the small set of visible tiles on the outside of the join. Each URI is unique.
    static String existingCoverSql(int count){
        return "WITH wanted(uri) AS (VALUES "+String.join(",",java.util.Collections.nCopies(count,"(?)"))+") "
                +"SELECT m.uri FROM wanted w CROSS JOIN media m ON m.uri=w.uri "
                +"WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"+HiddenSql.notPending("m");
    }

    static void applyDefaultFolders(android.content.Context context,AppDatabase db,Map<String,Models.FolderNode> nodes){
        if(nodes==null||nodes.isEmpty())return;
        Map<String,String> resolved=resolveFolderCoversBatch(context,db,new ArrayList<>(nodes.values()),FolderStatsCache.STICKY_SORT_KEY,false);
        for(Map.Entry<String,String> entry:resolved.entrySet()){
            Models.FolderNode node=nodes.get(entry.getKey());
            if(node!=null&&node.coverUri==null)node.coverUri=entry.getValue();
        }
    }
    static void folderMenu(Activity a,String key,String name,Runnable done){
        menu(a,name,folderQuery(key),id->folder(AppDatabase.get(a),key,id),done);
    }
    static void tagMenu(Activity a,Models.Tag tag,Runnable done){
        LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=tag.id;
        menu(a,tag.name,q,id->TagCatalog.cover(AppDatabase.get(a),tag.id,id),done);
    }
    interface Save {void set(long id);}
    static void rating(AppDatabase db,int bucket,long media){
        if(bucket<0||bucket>5)throw new IllegalArgumentException("评级无效");
        SQLiteDatabase wdb=db.getWritableDatabase();
        if(media==0){
            wdb.delete("library_settings","key IN (?,?)",
                    new String[]{RATING_COVER_PREFIX+bucket,RATING_DEFAULT_COVER_PREFIX+bucket});
            return;
        }
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT 1 FROM media m WHERE m.id=? AND m.rating=? AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"
                        +HiddenSql.notPending("m"),
                new String[]{""+media,""+bucket})){
            if(!c.moveToFirst())throw new IllegalArgumentException("请选择当前评级中的可用媒体");
        }
        wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                new Object[]{RATING_COVER_PREFIX+bucket,""+media});
    }

    static List<RatingStat> loadRatingStats(AppDatabase db){
        SQLiteDatabase sql=db.getReadableDatabase();
        int[] counts=new int[6];
        long[] latestIds=new long[6];
        try(Cursor c=sql.rawQuery(
                "SELECT m.rating,COUNT(*) AS cnt,MAX(CASE WHEN m.hidden=0 THEN m.id END) AS latest_id FROM media m"
                        +" WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.rating BETWEEN 0 AND 5"
                        +HiddenSql.visibilityClause("m","all")+HiddenSql.notPending("m")
                        +" GROUP BY rating",null)){
            while(c.moveToNext()){
                int r=c.getInt(0);
                if(r>=0&&r<=5){
                    counts[r]=c.getInt(1);
                    latestIds[r]=c.getLong(2);
                }
            }
        }
        String[] manualUris=new String[6];
        String[] stickyUris=new String[6];
        try(Cursor c=sql.rawQuery(
                "SELECT s.key,m.uri,m.rating FROM library_settings s"
                        +" JOIN media m ON CAST(s.value AS INTEGER)=m.id"
                        +" WHERE (s.key LIKE 'ratingCover:%' OR s.key LIKE 'ratingDefaultCover:%')"
                        +" AND m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"
                        +HiddenSql.notPending("m"),null)){
            while(c.moveToNext()){
                String key=c.getString(0);
                String uri=c.getString(1);
                int mediaRating=c.getInt(2);
                if(uri==null||uri.isEmpty())continue;
                if(key.startsWith(RATING_COVER_PREFIX)){
                    int bucket=parseBucket(key.substring(RATING_COVER_PREFIX.length()));
                    if(bucket>=0&&bucket==mediaRating)manualUris[bucket]=uri;
                }else if(key.startsWith(RATING_DEFAULT_COVER_PREFIX)){
                    int bucket=parseBucket(key.substring(RATING_DEFAULT_COVER_PREFIX.length()));
                    if(bucket>=0&&bucket==mediaRating)stickyUris[bucket]=uri;
                }
            }
        }
        List<Long> needLatestIds=new ArrayList<>(6);
        for(int b=0;b<6;b++){
            if(counts[b]>0&&manualUris[b]==null&&stickyUris[b]==null&&latestIds[b]>0L){
                needLatestIds.add(latestIds[b]);
            }
        }
        Map<Long,String> latestUriById=new HashMap<>(needLatestIds.size()*2+2);
        if(!needLatestIds.isEmpty()){
            String[] args=new String[needLatestIds.size()];
            for(int i=0;i<needLatestIds.size();i++)args[i]=Long.toString(needLatestIds.get(i));
            try(Cursor c=sql.rawQuery(
                    "SELECT m.id,m.uri FROM media m WHERE m.hidden=0 AND m.id IN ("+BulkMetadataEdit.marks(needLatestIds.size())+")"
                            +HiddenSql.notPending("m"),args)){
                while(c.moveToNext()){
                    String uri=c.getString(1);
                    if(uri!=null&&!uri.isEmpty())latestUriById.put(c.getLong(0),uri);
                }
            }
        }
        Map<Integer,Long> toPersistSticky=new LinkedHashMap<>();
        List<RatingStat> out=new ArrayList<>(6);
        for(int b=0;b<6;b++){
            String cover=null;
            if(counts[b]>0){
                if(manualUris[b]!=null){
                    cover=manualUris[b];
                }else if(stickyUris[b]!=null){
                    cover=stickyUris[b];
                }else if(latestIds[b]>0L){
                    cover=latestUriById.get(latestIds[b]);
                    if(cover!=null)toPersistSticky.put(b,latestIds[b]);
                }
            }
            out.add(new RatingStat(b,counts[b],cover));
        }
        if(!toPersistSticky.isEmpty()){
            try{
                SQLiteDatabase wdb=db.getWritableDatabase();
                if(!wdb.isReadOnly()){
                    wdb.beginTransactionNonExclusive();
                    try{
                        for(Map.Entry<Integer,Long> entry:toPersistSticky.entrySet()){
                            wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                                    new Object[]{RATING_DEFAULT_COVER_PREFIX+entry.getKey(),Long.toString(entry.getValue())});
                        }
                        wdb.setTransactionSuccessful();
                    }finally{wdb.endTransaction();}
                }
            }catch(Exception ignored){}
        }
        return out;
    }

    private static int parseBucket(String s){
        try{
            int v=Integer.parseInt(s);
            return (v>=0&&v<=5)?v:-1;
        }catch(NumberFormatException ignored){return -1;}
    }

    static String ratingCover(AppDatabase db,int bucket){
        if(bucket<0||bucket>5)return null;
        SQLiteDatabase sql=db.getReadableDatabase();
        try(Cursor pinned=sql.rawQuery("SELECT m.uri FROM library_settings s JOIN media m "
                +"ON CAST(s.value AS INTEGER)=m.id WHERE s.key=? AND m.rating=? AND m.deleted=0 "
                +"AND m.offline=0 AND m.excluded=0 AND m.hidden=0"+HiddenSql.notPending("m"),
                new String[]{RATING_COVER_PREFIX+bucket,""+bucket})){
            if(pinned.moveToFirst())return pinned.getString(0);
        }
        try(Cursor sticky=sql.rawQuery("SELECT m.uri FROM library_settings s JOIN media m "
                +"ON CAST(s.value AS INTEGER)=m.id WHERE s.key=? AND m.rating=? AND m.deleted=0 "
                +"AND m.offline=0 AND m.excluded=0 AND m.hidden=0"+HiddenSql.notPending("m"),
                new String[]{RATING_DEFAULT_COVER_PREFIX+bucket,""+bucket})){
            if(sticky.moveToFirst())return sticky.getString(0);
        }
        long latestId=0L;
        String latestUri=null;
        try(Cursor latest=sql.rawQuery(
                "SELECT m.id,m.uri FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0 AND m.rating=?"
                        +HiddenSql.notPending("m")+" ORDER BY m.id DESC LIMIT 1",
                new String[]{""+bucket})){
            if(latest.moveToFirst()){
                latestId=latest.getLong(0);
                latestUri=latest.getString(1);
            }
        }
        if(latestId>0L&&latestUri!=null&&!latestUri.isEmpty()){
            try{
                SQLiteDatabase wdb=db.getWritableDatabase();
                if(!wdb.isReadOnly()){
                    wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                            new Object[]{RATING_DEFAULT_COVER_PREFIX+bucket,Long.toString(latestId)});
                }
            }catch(Exception ignored){}
        }
        return latestUri;
    }
    static Set<Integer> ratingPins(AppDatabase db){
        Set<Integer> pins=new HashSet<>();
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT key FROM library_settings WHERE key LIKE 'ratingPin:%' AND value='1'",null)){
            while(c.moveToNext()){
                int bucket=parseBucket(c.getString(0).substring(RATING_PIN_PREFIX.length()));
                if(bucket>=0)pins.add(bucket);
            }
        }
        return pins;
    }

    static void pinRatings(AppDatabase db,Collection<Integer> buckets,boolean pin){
        if(buckets==null||buckets.isEmpty())return;
        SQLiteDatabase wdb=db.getWritableDatabase();
        wdb.beginTransaction();
        try{
            for(int bucket:buckets){
                if(bucket<0||bucket>5)continue;
                String key=RATING_PIN_PREFIX+bucket;
                if(pin)wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{key,"1"});
                else wdb.delete("library_settings","key=?",new String[]{key});
            }
            wdb.setTransactionSuccessful();
        }finally{wdb.endTransaction();}
    }

    static Set<String> modelPins(AppDatabase db){
        Set<String> pins=new HashSet<>();
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT key FROM library_settings WHERE key LIKE 'modelPin:%' AND value='1'",null)){
            while(c.moveToNext()){
                String id=c.getString(0).substring(MODEL_PIN_PREFIX.length());
                if(!id.isEmpty())pins.add(id);
            }
        }
        return pins;
    }

    static void pinModels(AppDatabase db,Collection<String> engineIds,boolean pin){
        if(engineIds==null||engineIds.isEmpty())return;
        SQLiteDatabase wdb=db.getWritableDatabase();
        wdb.beginTransaction();
        try{
            for(String engineId:engineIds){
                if(engineId==null||engineId.isEmpty())continue;
                String key=MODEL_PIN_PREFIX+engineId;
                if(pin)wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{key,"1"});
                else wdb.delete("library_settings","key=?",new String[]{key});
            }
            wdb.setTransactionSuccessful();
        }finally{wdb.endTransaction();}
    }

    static void modelCover(AppDatabase db,String engineId,long media){
        if(engineId==null||engineId.isEmpty())throw new IllegalArgumentException("模型无效");
        SQLiteDatabase wdb=db.getWritableDatabase();
        if(media==0){
            wdb.delete("library_settings","key IN (?,?)",
                    new String[]{MODEL_COVER_PREFIX+engineId,ModelRecommendationBrowser.MODEL_DEFAULT_COVER_PREFIX+engineId});
            return;
        }
        if(!available(db,media))throw new IllegalArgumentException("封面图片不可用，请重新选择");
        AssistEngine engine=AssistEngine.byId(engineId);
        if(engine!=null){
            try(Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT 1 FROM media m WHERE m.id=? AND "+AutoTagStore.LIVE+" AND "+AssistStore.cached(engine),
                    new String[]{Long.toString(media)})){
                if(!c.moveToFirst())throw new IllegalArgumentException("请选择当前模型推荐中的可用图片");
            }
        }
        wdb.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                new Object[]{MODEL_COVER_PREFIX+engineId,Long.toString(media)});
    }

    static String currentAction(LibraryQuery q){
        if(q==null||(!q.categoryCover&&!"folder".equals(q.mode))||"pending".equals(q.filter)||"trash".equals(q.filter)||"offline".equals(q.filter))return null;
        if(q.ratingBucket>=0&&q.ratingBucket<=5)return "设为当前评级缩略图";
        if("modelRecommendations".equals(q.mode)&&q.rule!=null&&!q.rule.isEmpty())return "设为当前模型推荐缩略图";
        if("folder".equals(q.mode)&&q.folder.contains("|"))return "设为当前文件夹缩略图";
        if("tag".equals(q.mode)&&q.id>0)return "设为当前标签缩略图";
        if(("album".equals(q.mode)||"smart".equals(q.mode))&&q.id>0)return "设为当前相册缩略图";
        return null;
    }
    static void current(Activity a,LibraryQuery query,long media,Runnable done){
        if(currentAction(query)==null)return;
        apply(a,id->{AppDatabase db=AppDatabase.get(a);
            if(query.ratingBucket>=0)rating(db,query.ratingBucket,id);
            else if("modelRecommendations".equals(query.mode))modelCover(db,query.rule,id);
            else if("folder".equals(query.mode))folder(db,query.folder,id);
            else if("tag".equals(query.mode))TagCatalog.cover(db,query.id,id);
            else album(db,query.id,id);
        },media,done);
    }
    static void menu(Activity a,String title,LibraryQuery query,Save save,Runnable done){
        new GalleryDialogBuilder(a).setTitle(title+" · 缩略图").setItems(new String[]{"更换缩略图","恢复默认缩略图"},(d,n)->{
            if(n==0)MediaPicker.chooseCover(a,query,m->apply(a,save,m.id,done));
            else apply(a,save,0,done);
        }).setNegativeButton("取消",null).show();
    }
    static void apply(Activity a,Save save,long id,Runnable done){
        try{save.set(id);done.run();Ui.toast(a,id==0?"已恢复默认缩略图":"已更换缩略图");}
        catch(Exception e){Ui.toast(a,SidecarManager.message(e));}
    }
}
