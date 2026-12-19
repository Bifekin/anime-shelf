package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Similar groups are identified by their sorted member IDs across index generations. */
public final class SimilarReview {
    public static final String CHANGED=".SIMILAR_IMAGES_CHANGED";

    /** One row per visible pending group, independent of the last in-page filter. */
    static int pendingGroupCount(AppDatabase db){
        String groups=clusterSql("all",List.of(),true);
        return (int)android.database.DatabaseUtils.longForQuery(db.getReadableDatabase(),
                "SELECT COUNT(*) FROM ("+groups+") WHERE pending=1",null);
    }

    public record Group(long leader,String signature,List<Long> members,List<Long> selected,boolean ignored,
                        boolean crossDirectory,boolean identical,boolean sameName){
        public Group(long leader,String signature,List<Long> members,List<Long> selected,boolean ignored){
            this(leader,signature,members,selected,ignored,false,false,false);
        }
    }
    public record Candidate(Models.MediaItem image,int tagCount,long folderModified){}
    public record Annotations(List<String> tags,List<String> albums){}
    public record StackResult(Group group,long newStack,boolean crossDirectory){}
    private final AppDatabase db;
    private final Context context;

    public SimilarReview(Context context){
        this.context=context.getApplicationContext();
        db=AppDatabase.get(context);
    }

    // LibraryQuery already enforces visibility and pending state for its outer row.
    static String indexedImage(){return AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE;}

    // Reuse the index digest only when it describes this media revision. A disagreement
    // between the two stored hashes is never sufficient evidence for deduplication.
    private static final String DIGEST="CASE WHEN NULLIF(m.hash,'') IS NULL THEN e.digest"
            +" WHEN NULLIF(e.digest,'') IS NULL OR m.hash=e.digest COLLATE NOCASE THEN m.hash END";
    private static final String INDEXED=" JOIN image_search_features e ON e.media_id=m.id AND "
            +ImageSearchIndex.MATCH+" AND e.summary IS NOT NULL";
    static Map<Long,String> indexedDigests(SQLiteDatabase sql,List<Long> ids){
        Map<Long,String> result=new LinkedHashMap<>();
        for(int first=0;first<ids.size();first+=400){
            var page=ids.subList(first,Math.min(ids.size(),first+400));
            try(Cursor c=sql.rawQuery("SELECT m.id,lower("+DIGEST+") FROM media m"+INDEXED
                    +" WHERE m.hidden=0 AND m.id IN ("+StackRepository.marks(page.size())+")",StackRepository.args(page))){
                while(c.moveToNext())if(BackupMedia.validDigest(c.getString(1)))result.put(c.getLong(0),c.getString(1));
            }
        }
        return result;
    }

    private static String visible(String filter){
        return AutoTagStore.LIVE+com.animeshelf.app.hidden.HiddenSql.visibilityClause("m",filter)
                +com.animeshelf.app.hidden.HiddenSql.pendingExclusion("m");
    }

    // Match StackRepository.key for MediaStore folders, SAF parents and root-level files.
    private static final String DIRECTORY="lower(m.volume)||'|'||CASE"
            +" WHEN COALESCE(m.folder_key,'') NOT IN ('','未分类') THEN m.folder_key"
            +" WHEN COALESCE(m.document_parent,'')<>'' THEN 'document|'||m.document_parent"
            +" WHEN m.hidden=0 AND COALESCE(m.path,'')<>'' THEN 'path|'||substr(m.path,1,length(m.path)-length(m.name)-1)"
            +" ELSE NULL END";

    static String clusterSql(String filter,Collection<Long> leaders,boolean pendingOnly){
        return clusterSql(filter,leaders,pendingOnly,0,false);
    }

    static String clusterSql(String filter,Collection<Long> leaders,boolean pendingOnly,int mask,boolean badges){
        String restrict=leaders.isEmpty()?"":" AND p.leader IN("
                +leaders.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","))+")";
        // Build only the columns required for this query. Default index loading does not classify groups.
        String source="SELECT p.leader,p.media_id,m.date_modified,m.stack_id"
                +(badges||(mask&3)!=0?","+DIRECTORY+" AS directory":"")
                +(badges||(mask&4)!=0?",lower(m.name) AS filename":"")
                +(badges||(mask&8)!=0?",CASE WHEN m.hidden=0 THEN lower("+DIGEST+") END AS digest":"")
                +" FROM similar_image_members p JOIN media m ON m.id=p.media_id"+INDEXED
                +" WHERE p.run="+ImageSearchIndex.SIMILAR_RUN+restrict+" AND "+visible(filter);
        String representative="CAST(substr(MAX(printf('%020d:%020d',"
                +"CASE WHEN date_modified>0 THEN date_modified ELSE 0 END,media_id)),22) AS INTEGER) representative,COUNT(*) visible_count";
        String cross="MIN(directory)<>MAX(directory)";
        String same="COUNT(directory)=COUNT(*) AND MIN(directory)=MAX(directory)";
        String named="COUNT(*)>COUNT(DISTINCT filename)";
        String exact="COUNT(digest)=COUNT(*) AND MIN(digest)=MAX(digest)"
                +" AND length(MIN(digest))=64 AND MIN(digest) NOT GLOB '*[^0-9a-f]*'"
                +" AND COUNT(*)=(SELECT COUNT(*) FROM similar_image_members raw WHERE raw.run="+ImageSearchIndex.SIMILAR_RUN
                +" AND raw.leader=visible_rows.leader)";
        // Only the visible members of one old stack plus loose images form an append suggestion.
        String append="MIN(stack_id)=0 AND MIN(NULLIF(stack_id,0))=MAX(stack_id)";
        String flags=badges?",CASE WHEN "+append+" THEN SUM(stack_id>0) ELSE 0 END AS existing_count,"
                +"CASE WHEN "+cross+" THEN 1 ELSE 0 END"
                +" + CASE WHEN "+exact+" THEN 2 ELSE 0 END"
                +" + CASE WHEN "+named+" THEN 4 ELSE 0 END AS review_flags":"";
        String having=" GROUP BY leader HAVING COUNT(*)>=2";
        if((mask&1)!=0)having+=" AND "+cross;
        if((mask&2)!=0)having+=" AND "+same;
        if((mask&4)!=0)having+=" AND "+named;
        if((mask&8)!=0)having+=" AND "+exact;
        if((mask&LibraryQuery.NEW_STACK)!=0)having+=" AND MAX(stack_id)=0";
        if((mask&LibraryQuery.APPEND_STACK)!=0)having+=" AND "+append;
        if(!pendingOnly)return "SELECT leader,"+representative+flags+" FROM ("+source+") visible_rows"+having;
        String ordered=source+" ORDER BY p.leader,p.media_id LIMIT -1";
        return "SELECT signatures.*, (ig.signature IS NOT NULL OR inherited.leader IS NOT NULL) ignored,"
                +" (has_loose=1 AND ig.signature IS NULL AND inherited.leader IS NULL) pending"
                +" FROM (SELECT leader,"+representative+flags+",group_concat(media_id) signature,"
                +" MAX(stack_id=0) has_loose FROM ("+ordered+") visible_rows"+having+") signatures"
                +" LEFT JOIN similar_ignored_groups ig ON ig.signature=signatures.signature"
                +" LEFT JOIN similar_inherited inherited ON inherited.run="+ImageSearchIndex.SIMILAR_RUN
                +" AND inherited.leader=signatures.leader";
    }

    public List<Group> forLeaders(Collection<Long> leaders,LibraryQuery scope){
        return loadGroups(leaders,scope,null);
    }

    public List<Group> forSelection(List<Long> ids,LibraryQuery scope){
        if(ids.isEmpty())return List.of();
        Set<Long> leaders=new java.util.LinkedHashSet<>();
        SQLiteDatabase sql=db.getReadableDatabase();
        for(int start=0;start<ids.size();start+=400){
            List<Long> page=ids.subList(start,Math.min(start+400,ids.size()));
            try(Cursor c=sql.rawQuery("SELECT DISTINCT leader FROM similar_image_members WHERE run="+ImageSearchIndex.SIMILAR_RUN
                    +" AND media_id IN("+StackRepository.marks(page.size())+")",StackRepository.args(page))){
                while(c.moveToNext())leaders.add(c.getLong(0));
            }
        }
        return loadGroups(leaders,scope,new HashSet<>(ids));
    }

    private List<Group> loadGroups(Collection<Long> leaders,LibraryQuery scope,Set<Long> selected){
        SQLiteDatabase sql=db.getReadableDatabase();
        List<Long> requested=new ArrayList<>(leaders);
        List<Group> groups=new ArrayList<>();
        for(int start=0;start<requested.size();start+=400){
            List<Long> page=requested.subList(start,Math.min(start+400,requested.size()));
            Map<Long,List<Long>> members=new LinkedHashMap<>();
            Map<Long,String> directories=new LinkedHashMap<>(), names=new LinkedHashMap<>(), hashes=new LinkedHashMap<>();
            Map<Long,Integer> totals=new LinkedHashMap<>();
            int mask=scope.groupFilters();
            boolean classify=(mask&(LibraryQuery.NEW_STACK|LibraryQuery.APPEND_STACK))!=0;
            Map<Long,Long> stackByGroup=classify?new HashMap<>():null;
            Set<Long> withLoose=classify?new HashSet<>():null;
            String restrict="p.run="+ImageSearchIndex.SIMILAR_RUN
                    +" AND p.leader IN("+StackRepository.marks(page.size())+")";
            String[] args=StackRepository.args(page);
            Set<Long> inherited=new HashSet<>();
            try(Cursor c=sql.rawQuery("SELECT p.leader,COUNT(*),"+SimilarIgnoreState.ignored("p.run","p.leader")
                    +" FROM similar_image_members p WHERE "+restrict+" GROUP BY p.leader",args)){
                while(c.moveToNext()){
                    totals.put(c.getLong(0),c.getInt(1));
                    if(c.getInt(2)!=0)inherited.add(c.getLong(0));
                }
            }
            try(Cursor c=sql.rawQuery("SELECT p.leader,p.media_id,m.volume,m.relative_path,m.document_parent,"
                    +"m.path,m.hidden,m.name,"+DIGEST+(classify?",m.stack_id":"")+" FROM similar_image_members p"
                    +" JOIN media m ON m.id=p.media_id"+INDEXED+" WHERE "+restrict+" AND "+visible(scope.filter)
                    +" ORDER BY p.leader,p.media_id",args)){
                while(c.moveToNext()){
                    long id=c.getLong(1);
                    members.computeIfAbsent(c.getLong(0),k->new ArrayList<>()).add(id);
                    String key=StackRepository.key(c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getInt(6)!=0);
                    if(!key.endsWith("|未分类"))directories.put(id,key);
                    names.put(id,c.getString(7).toLowerCase(java.util.Locale.ROOT));
                    if(c.getInt(6)==0&&!c.isNull(8))hashes.put(id,c.getString(8).toLowerCase(java.util.Locale.ROOT));
                    if(classify){
                        long leader=c.getLong(0),stack=c.getLong(9);
                        if(stack==0)withLoose.add(leader);
                        else stackByGroup.merge(leader,stack,(a,b)->a.equals(b)?a:-1L);
                    }
                }
            }
            Map<Long,String> signatures=new LinkedHashMap<>();
            for(var entry:members.entrySet()){
                List<Long> ids=entry.getValue();
                if(ids.size()<2)continue;
                StringBuilder signature=new StringBuilder();
                for(long id:ids){
                    if(signature.length()>0)signature.append(',');
                    signature.append(id);
                }
                signatures.put(entry.getKey(),signature.toString());
            }
            if(signatures.isEmpty())continue;
            Set<String> ignored=new HashSet<>();
            try(Cursor c=sql.rawQuery("SELECT signature FROM similar_ignored_groups WHERE signature IN ("
                    +StackRepository.marks(signatures.size())+")",signatures.values().toArray(new String[0]))){
                while(c.moveToNext())ignored.add(c.getString(0));
            }
            for(var entry:signatures.entrySet()){
                List<Long> all=members.get(entry.getKey());
                List<Long> picked=selected==null?all:all.stream().filter(selected::contains)
                        .collect(java.util.stream.Collectors.toList());
                if(picked.isEmpty())continue;
                String digest=hashes.get(all.get(0));
                boolean exact=all.size()==totals.getOrDefault(entry.getKey(),0)&&BackupMedia.validDigest(digest);
                Set<String> places=new HashSet<>(),filenames=new HashSet<>();
                boolean unknown=false;
                for(long id:all){
                    if(directories.containsKey(id))places.add(directories.get(id));else unknown=true;
                    filenames.add(names.get(id));
                    if(exact&&!digest.equals(hashes.get(id)))exact=false;
                }
                boolean cross=places.size()>1,sameName=filenames.size()<all.size();
                if((mask&LibraryQuery.NEW_STACK)!=0&&stackByGroup.containsKey(entry.getKey()))continue;
                if((mask&LibraryQuery.APPEND_STACK)!=0&&(!withLoose.contains(entry.getKey())
                        ||stackByGroup.getOrDefault(entry.getKey(),0L)<=0))continue;
                if(((mask&LibraryQuery.CROSS)!=0&&!cross)||((mask&LibraryQuery.SAME)!=0&&(unknown||cross))
                        ||((mask&LibraryQuery.NAMED)!=0&&!sameName)||((mask&LibraryQuery.EXACT)!=0&&!exact))continue;
                // A partial selection never unlocks merging even when the whole group matched.
                exact&=picked.size()==all.size();
                groups.add(new Group(entry.getKey(),entry.getValue(),List.copyOf(all),
                        List.copyOf(picked),inherited.contains(entry.getKey())||ignored.contains(entry.getValue()),cross,exact,sameName));
            }
        }
        return groups;
    }

    // Match the grid's pending, filename and group filters, restricted to selected leaders.
    // A visible subset must never grant permission to merge the rest of a group.
    Set<Long> completeInScope(List<Group> groups,LibraryQuery scope){
        Set<Long> valid=new HashSet<>();
        if(!scope.similarClusters())return valid;
        var condition=scope.where(db);
        for(int start=0;start<groups.size();start+=400){
            Map<Long,Integer> sizes=new LinkedHashMap<>();
            for(Group group:groups.subList(start,Math.min(start+400,groups.size())))
                sizes.put(group.leader(),group.members().size());
            String query="SELECT g.leader,COUNT(*) FROM "+scope.from(sizes.keySet())
                    +" WHERE "+condition.where+" GROUP BY g.leader";
            try(Cursor rows=db.getReadableDatabase().rawQuery(query,condition.args.toArray(new String[0]))){
                while(rows.moveToNext()){
                    long leader=rows.getLong(0);
                    if(rows.getInt(1)==sizes.getOrDefault(leader,-1))valid.add(leader);
                }
            }
        }
        return valid;
    }

    /** A normal gallery selection has no similarity run. Snapshot it in the user's order. */
    record SingleSelection(Group group,List<Candidate> items,Map<Long,Annotations> details) {}

    SingleSelection singleCrossDirectoryGroup(List<Long> selected,LibraryQuery scope) throws IOException {
        List<Long> ids=List.copyOf(new java.util.LinkedHashSet<>(selected));
        if(ids.size()<2)throw new IOException("请选择至少两张图片");
        if("hidden".equals(scope.filter))throw new IOException("请先取消隐藏，再处理跨目录图片");
        StackRepository repository=new StackRepository(db);
        List<Models.MediaItem> rows=repository.selected(ids,scope);
        if(rows.size()!=ids.size())throw new IOException("所选图片已变化，请重新选择可用图片");
        if(repository.canGroup(rows))throw new IOException("图片已在同一目录，请直接堆叠");

        Map<Long,Models.MediaItem> images=new LinkedHashMap<>();
        Set<String> names=new HashSet<>();
        boolean sameName=false;
        for(Models.MediaItem item:rows){
            if(item.hidden)throw new IOException("请先取消隐藏，再处理跨目录图片");
            images.put(item.id,item);
            if(!names.add(item.name.toLowerCase(java.util.Locale.ROOT)))sameName=true;
        }
        // Leader zero is reserved for an explicit selection. Never invent a similar run
        // or query image_search_features in builds that have no search index.
        String signature=ids.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        Group group=new Group(0,signature,ids,ids,false,true,false,sameName);
        var times=folderTimes();
        var details=annotations(group);
        List<Candidate> items=new ArrayList<>(ids.size());
        for(long id:ids){
            Models.MediaItem image=images.get(id);
            items.add(candidate(image,details.get(id).tags().size(),times));
        }
        return new SingleSelection(group,items,details);
    }

    private static Candidate candidate(Models.MediaItem image,int tags,Map<String,Long> times){
        String key=image.volume.toLowerCase(java.util.Locale.ROOT)+"|"
                +(image.relativePath==null||image.relativePath.isEmpty()?"":FolderUtils.normalize(image.relativePath));
        return new Candidate(image,tags,times.getOrDefault(key,0L));
    }

    /** Check bytes off the UI thread even when the gallery has no saved hashes.
     * Only publish a digest after all files agreed. The merge rechecks the files. */
    String commonDigest(List<Candidate> items,java.util.function.BooleanSupplier cancelled) {
        long size=items.get(0).image().size;
        for(Candidate item:items)if(item.image().hidden||item.image().size!=size)return null;
        byte[] buffer=new byte[128*1024];
        String expected=null;
        try{
            for(Candidate item:items){
                if(cancelled.getAsBoolean())return null;
                String hash=StorageAccess.hash(context,android.net.Uri.parse(item.image().uri),cancelled,buffer);
                if(!MediaMetadataMerger.isValidSha256(hash)||expected!=null&&!expected.equals(hash))return null;
                expected=hash;
            }
            return expected;
        }catch(Exception unavailable){
            return null;
        }
    }

    /** A review session snapshots folder activity once. No filesystem walk or per-card tag query. */
    public Map<String,Long> folderTimes(){
        return FolderStatsCache.folderModifiedMap(db);
    }

    /** Hydrate just the requested groups. The workbench pages interactively and batches bulk reads. */
    public Map<Long,Candidate> candidates(Collection<Group> groups, Map<String,Long> folderTimes) throws IOException {
        Map<Long,Long> expected=new LinkedHashMap<>();
        for(Group group:groups)for(long id:group.selected())expected.put(id,group.leader());
        List<Long> ids=new ArrayList<>(expected.keySet());
        Map<Long,Candidate> result=new LinkedHashMap<>();
        for(int start=0;start<ids.size();start+=400){
            List<Long> part=ids.subList(start,Math.min(start+400,ids.size()));
            String[] args=StackRepository.args(part);
            String marks=StackRepository.marks(part.size());
            Map<Long,Integer> counts=new LinkedHashMap<>();
            try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.id,m.tag_count,p.leader FROM media m"
                    +" JOIN similar_image_members p ON p.media_id=m.id AND p.run="+ImageSearchIndex.SIMILAR_RUN
                    +" WHERE m.id IN("+marks+")",args)){
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    if(expected.get(id)==rows.getLong(2))counts.put(id,rows.getInt(1));
                }
            }
            for(Models.MediaItem m:db.rawMedia("SELECT m.*,"+DIGEST+" AS duplicate_hash FROM media m"+INDEXED
                    +" WHERE m.id IN("+marks+") AND "+visible("all"),args,false)){
                Integer count=counts.get(m.id);
                if(count==null)continue;
                result.put(m.id,candidate(m,count,folderTimes));
            }
        }
        if(result.size()!=ids.size())throw new IOException("图片或相似组已变化，请重新选择");
        return result;
    }

    public Map<Long,Annotations> annotations(Group group){
        Map<Long,List<String>> tags=new LinkedHashMap<>(),albums=new LinkedHashMap<>();
        List<Long> ids=group.selected();
        for(int start=0;start<ids.size();start+=400){
            List<Long> part=ids.subList(start,Math.min(start+400,ids.size()));
            String[] args=StackRepository.args(part);
            String marks=StackRepository.marks(part.size());
            try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT mt.media_id,t.name FROM media_tags mt"
                    +" JOIN tags t ON t.id=mt.tag_id WHERE mt.media_id IN("+marks+") ORDER BY t.name COLLATE NOCASE",args)){
                while(rows.moveToNext())tags.computeIfAbsent(rows.getLong(0),k->new ArrayList<>()).add(rows.getString(1));
            }
            try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT ai.media_id,a.name FROM album_items ai"
                    +" JOIN albums a ON a.id=ai.album_id WHERE a.is_smart=0 AND ai.media_id IN("+marks+")"
                    +" ORDER BY a.name COLLATE NOCASE",args)){
                while(rows.moveToNext())albums.computeIfAbsent(rows.getLong(0),k->new ArrayList<>()).add(rows.getString(1));
            }
        }
        Map<Long,Annotations> result=new LinkedHashMap<>();
        for(long id:ids)result.put(id,new Annotations(tags.getOrDefault(id,List.of()),albums.getOrDefault(id,List.of())));
        return result;
    }

    /** A direct ignore on disjoint groups has no other matching parents. For a same-run
     * undo keep the few leader IDs instead of rebuilding all coverage for the gallery. */
    private static final class Added extends java.util.AbstractMap<String,Long>{
        final String run;
        final long epoch;
        final long[] leaders;
        final Map<String,Long> records;
        long revision;
        Added(String run,long epoch,int count){
            this.run=run;
            this.epoch=epoch;
            leaders=new long[count];
            records=new LinkedHashMap<>();
        }
        void add(long leader,String signature,long created){
            leaders[records.size()]=leader;
            records.put(signature,created);
        }
        @Override public int size(){return records.size();}
        @Override public Set<Map.Entry<String,Long>> entrySet(){return java.util.Collections.unmodifiableMap(records).entrySet();}
        @Override public Long get(Object key){return records.get(key);}
    }

    private static final java.util.concurrent.atomic.AtomicLong lastReceipt=new java.util.concurrent.atomic.AtomicLong();

    private static long newReceipt(){
        long now=System.currentTimeMillis();
        return lastReceipt.updateAndGet(previous->Math.max(now,previous+1));
    }

    /** Explicit workbench selections must still be the complete, visible published group. */
    public Map<String,Long> ignore(Collection<Group> groups){
        var sql=db.getWritableDatabase();
        Added added;
        sql.beginTransactionNonExclusive();
        try{
            String run=BatchStore.run(sql);
            added=new Added(run,FileJobs.epoch(context),groups.size());
            long time=newReceipt();
            for(Group group:groups){
                if(group.ignored())continue;
                if(group.selected().size()!=group.members().size())
                    throw new IllegalStateException("请选择完整相似组后再忽略");
                String query="SELECT signature FROM ("+clusterSql("all",List.of(group.leader()),true)+")"
                        +" WHERE ignored=0 AND visible_count=(SELECT COUNT(*) FROM similar_image_members WHERE run=? AND leader=?)";
                try(Cursor rows=sql.rawQuery(query,new String[]{run,""+group.leader()})){
                    if(!rows.moveToFirst()||!group.signature().equals(rows.getString(0))
                            ||!ImageScope.current(sql))throw new IllegalStateException("相似组已变化，请刷新后重试");
                }
                sql.execSQL("INSERT INTO similar_ignored_groups(signature,created_at) VALUES(?,?)",
                        new Object[]{group.signature(),time});
                SimilarIgnoreState.mark(sql,run,List.of(group.leader()));
                added.add(group.leader(),group.signature(),time);
            }
            added.revision=SimilarIgnoreState.revision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return added;
    }

    private boolean matches(SQLiteDatabase sql,String run,long epoch,StackScopeState.Inputs request,long revision){
        return epoch==FileJobs.epoch(context)&&java.util.Objects.equals(run,BatchStore.run(sql))
                &&request.equals(StackScopeState.capture(sql))
                &&revision==SimilarIgnoreState.revision(sql)&&ImageScope.current(sql);
    }

    public Map<String,Long> ignoreSelection(List<Long> leaders,List<Long> selected,LibraryQuery scope,
                                             String run,long epoch)throws IOException{
        var sql=db.getWritableDatabase();
        var request=StackScopeState.capture(sql);
        long revision=SimilarIgnoreState.revision(sql);
        if(!matches(sql,run,epoch,request,revision))throw BatchStore.changed();
        var entries=new ArrayList<>(chosen(leaders,selected,scope,false).entrySet());
        var added=new Added(run,epoch,entries.size());
        long time=newReceipt();
        for(int start=0;start<entries.size();start+=StackRepository.PAGE){
            sql.beginTransactionNonExclusive();
            try{
                if(!matches(sql,run,epoch,request,revision)){
                    if(added.isEmpty())throw BatchStore.changed();
                    break;
                }
                var page=entries.subList(start,Math.min(entries.size(),start+StackRepository.PAGE));
                String values=String.join(",",java.util.Collections.nCopies(page.size(),"(?,?)"));
                Object[] args=new Object[2*page.size()];
                var keys=new ArrayList<Long>();
                int bind=0;
                for(var entry:page){
                    String signature=entry.getValue();
                    args[bind++]=signature;
                    args[bind++]=time;
                    added.add(entry.getKey(),signature,time);
                    keys.add(entry.getKey());
                }
                sql.execSQL("INSERT INTO similar_ignored_groups(signature,created_at) VALUES "+values,args);
                SimilarIgnoreState.mark(sql,run,keys);
                added.revision=revision=SimilarIgnoreState.revision(sql);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        return added;
    }

    public SimilarIgnoreState.Removal previewUnignore(List<Long> leaders,List<Long> selected,LibraryQuery scope,
                                                     String run,long epoch)throws IOException{
        var sql=db.getReadableDatabase();
        var request=StackScopeState.capture(sql);
        long revision=SimilarIgnoreState.revision(sql);
        if(scope.similarState!=3||!matches(sql,run,epoch,request,revision))throw BatchStore.changed();
        var removal=SimilarIgnoreState.preview(sql,chosen(leaders,selected,scope,true),revision,run,epoch,request);
        if(!matches(sql,run,epoch,request,revision))throw BatchStore.changed();
        return removal;
    }

    public void changeIgnore(SimilarIgnoreState.Removal removal,boolean undo)throws IOException{
        var sql=db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            if(!matches(sql,removal.run,removal.epoch,removal.request,undo?removal.undoRevision:removal.revision))
                throw BatchStore.changed();
            SimilarIgnoreState.change(sql,removal,undo);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    // The direct path never grants permission to remove a larger parent decision.
    int unignoreSelection(List<Long> leaders,List<Long> selected,LibraryQuery scope,
                          String run,long epoch)throws IOException{
        var removal=previewUnignore(leaders,selected,scope,run,epoch);
        if(removal.needsConfirmation())throw BatchStore.changed();
        changeIgnore(removal,false);
        return removal.groups();
    }

    /** A filtered thumbnail or an incomplete pick cannot change its siblings' status. */
    private Map<Long,String> chosen(List<Long> leaders,List<Long> selected,LibraryQuery scope,boolean restore){
        if(!scope.similarClusters()||leaders.isEmpty()||selected!=null&&selected.isEmpty())return Map.of();
        var sql=db.getReadableDatabase();
        var wanted=new HashSet<>(leaders);
        Set<Long> picks=selected==null?null:new HashSet<>(selected);
        var subset=leaders.size()<=StackRepository.PAGE?leaders:List.<Long>of();
        boolean wholeGroups="all".equals(scope.filter)&&scope.volume.isEmpty()&&scope.stackScope.isEmpty()
                &&scope.filename.isEmpty()&&scope.text.isEmpty()&&scope.matchedStack==0
                &&(scope.similarState==1||scope.similarState==3);
        String query;
        String[] args=null;
        if(wholeGroups){
            query="SELECT leader,signature,visible_count n FROM ("+clusterSql(scope.filter,subset,true,scope.groupFilters(),false)
                    +") WHERE "+(restore?"ignored":"pending")+"=1";
        }else{
            var filter=scope.where(db);
            args=filter.args.toArray(new String[0]);
            query="SELECT leader,group_concat(member) signature,COUNT(*) n FROM (SELECT g.leader,m.id member,clusters.visible_count total FROM "
                    +scope.from(subset,false)+" WHERE ("+filter.where+") ORDER BY g.leader,m.id LIMIT -1)"
                    +" GROUP BY leader HAVING COUNT(*)=MAX(total) AND COUNT(*)>=2";
        }
        // Keep predicates on the completed aggregate. Older SQLite versions otherwise push
        // the correlated signature check into HAVING and reject group_concat().
        query="SELECT hits.leader,hits.signature FROM ("+query+" LIMIT -1) hits WHERE hits.n=(SELECT COUNT(*)"
                +" FROM similar_image_members raw WHERE raw.run="+ImageSearchIndex.SIMILAR_RUN+" AND raw.leader=hits.leader)";
        if(!restore&&!wholeGroups)query+=" AND NOT "+SimilarIgnoreState.ignored(ImageSearchIndex.SIMILAR_RUN,"hits.leader")
                +" AND NOT EXISTS(SELECT 1 FROM similar_ignored_groups ig WHERE ig.signature=hits.signature)";
        var signatures=new LinkedHashMap<Long,String>();
        try(Cursor cursor=sql.rawQuery(query,args)){
            while(cursor.moveToNext()){
                long leader=cursor.getLong(0);
                if(!wanted.contains(leader))continue;
                String signature=cursor.getString(1);
                if(picks==null||fullySelected(signature,picks))signatures.put(leader,signature);
            }
        }
        return signatures;
    }

    private static boolean fullySelected(String signature,Set<Long> selected){
        int start=0;
        while(start<signature.length()){
            int end=signature.indexOf(',',start);
            if(end<0)end=signature.length();
            if(!selected.contains(Long.parseLong(signature.substring(start,end))))return false;
            start=end+1;
        }
        return true;
    }

    public void undoIgnore(Map<String,Long> added)throws IOException{
        if(added.isEmpty())return;
        var sql=db.getWritableDatabase();
        long epoch=FileJobs.epoch(context);
        String run=BatchStore.run(sql);
        long revision=SimilarIgnoreState.revision(sql);
        long[] reset;
        if(added instanceof Added receipt&&epoch!=receipt.epoch)throw BatchStore.changed();
        if(added instanceof Added receipt&&run.equals(receipt.run)&&revision==receipt.revision)
            reset=receipt.size()==receipt.leaders.length?receipt.leaders:java.util.Arrays.copyOf(receipt.leaders,receipt.size());
        else reset=SimilarIgnoreState.undoTargets(sql,run,added);
        sql.beginTransactionNonExclusive();
        try{
            if(epoch!=FileJobs.epoch(context)||!run.equals(BatchStore.run(sql))||revision!=SimilarIgnoreState.revision(sql))
                throw BatchStore.changed();
            SimilarIgnoreState.remove(sql,added);
            SimilarIgnoreState.alter(sql,run,reset,false);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    public int ignoredCount(){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM similar_ignored_groups",null)){
            return c.moveToFirst()?c.getInt(0):0;
        }
    }

    public void resetIgnored(){
        var sql=db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            sql.delete("similar_ignored_groups",null,null);
            sql.delete("similar_inherited",null,null);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    public StackResult stack(Group group,LibraryQuery scope)throws Exception{
        synchronized(SidecarManager.LOCK){
            if(!ImageScope.current(db.getReadableDatabase()))throw BatchStore.changed();
            List<Group> current=loadGroups(List.of(group.leader()),scope,new HashSet<>(group.selected()));
            if(current.size()!=1||current.get(0).ignored()||!current.get(0).signature().equals(group.signature()))
                throw new IOException("相似组已变化，请刷新后重试");
            StackRepository repo=new StackRepository(db);
            List<Models.MediaItem> rows=repo.selected(group.selected(),null);
            if(rows.size()!=group.selected().size()||rows.size()<2)throw new IOException("请在同一相似组内选择至少两张有效图片");
            BatchStore.requireClosure(db.getReadableDatabase(),rows,0);
            if(!repo.canGroup(rows))return new StackResult(group,0,true);
            boolean fresh=rows.stream().allMatch(m->m.stackId==0);
            long stack=repo.groupSimilar(group.selected(),group.leader());
            return new StackResult(group,fresh?stack:0,false);
        }
    }

    public void undoStack(StackResult result){undoStack(result,0L);}

    public void undoStack(StackResult result,long source){
        undoStack(result.newStack(),result.group().selected(),source);
    }

    void undoStack(long id,List<Long> members,long source){
        synchronized(SidecarManager.LOCK){
            StackRepository repo=new StackRepository(db);
            var groups=repo.groups(List.of(id),null);
            if(groups.size()==1&&new HashSet<>(members).equals(
                    new HashSet<>(groups.get(0).images().stream().map(m->m.id).collect(java.util.stream.Collectors.toList()))))
                repo.dissolve(List.of(id));
        }
        stacksChanged(source);
    }

    public void stacksChanged(){stacksChanged(0L);}
    public void stacksChanged(long source){StackRepository.changed(context,source);}
}
