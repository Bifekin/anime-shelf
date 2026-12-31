package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import com.animeshelf.app.hidden.HiddenSql;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// Membership and stack covers affect presentation only. Collection stats count physical
// media, so stack edits refresh browsers via changed() without expiring library_rev.
final class StackRepository {
    static final int PAGE = 400;
    private final AppDatabase db;
    // Protected by SidecarManager.LOCK. Active moves may span several file transactions.
    private static final Map<Long, Integer> MOVING = new LinkedHashMap<>();

    static void holdMove(long stack) { MOVING.merge(stack,1,Integer::sum); }
    static void releaseMove(long stack) {
        MOVING.computeIfPresent(stack,(id,count)->count==1?null:count-1);
    }

    StackRepository(AppDatabase db) { this.db = db; }

    boolean exists(long stack) {
        try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT 1 FROM media_stacks WHERE id=?",args(List.of(stack)))) {
            return rows.moveToFirst();
        }
    }

    record DissolveTarget(List<Long> stacks,List<Long> cards,int total,int outside,long epoch,String revision){}

    // Only folded cards participate. Album and search scopes can hide some of their members.
    DissolveTarget previewDissolve(StackSelection.Targets selection,LibraryQuery query)throws IOException{
        var sql=db.getReadableDatabase();
        long epoch=FileJobs.epoch(db.context());
        String revision=BrowseIndexCache.revision(db);
        var wanted=new LinkedHashSet<>(selection.stacks);
        var cards=new ArrayList<Long>();
        var scope=query.where(db);
        for(int first=0;first<selection.size();first+=PAGE){
            var page=selection.subList(first,Math.min(first+PAGE,selection.size()));
            var params=new ArrayList<>(scope.args);
            for(long id:page)params.add(Long.toString(id));
            try(Cursor c=sql.rawQuery("SELECT m.id,m.stack_id FROM "+query.from()+" WHERE ("+scope.where
                    +") AND m.id IN ("+marks(page.size())+") AND m.deleted=0 AND m.offline=0",
                    params.toArray(new String[0]))){
                while(c.moveToNext())if(wanted.remove(c.getLong(1)))cards.add(c.getLong(0));
            }
        }
        if(!wanted.isEmpty()||cards.isEmpty())throw BatchStore.changed();
        int total=0;
        for(int first=0;first<selection.stacks.size();first+=PAGE){
            var page=selection.stacks.subList(first,Math.min(first+PAGE,selection.stacks.size()));
            try(Cursor c=sql.rawQuery("SELECT stack_id,COUNT(*) FROM media_stack_items WHERE stack_id IN ("
                    +marks(page.size())+") GROUP BY stack_id",args(page))){
                if(c.getCount()!=page.size())throw BatchStore.changed();
                while(c.moveToNext()){
                    if(c.getInt(1)<2)throw BatchStore.changed();
                    total+=c.getInt(1);
                }
            }
        }
        if(epoch!=FileJobs.epoch(db.context())||!revision.equals(BrowseIndexCache.revision(db)))throw BatchStore.changed();
        int outside=0;
        if("globalSearch".equals(query.mode)){
            var linked=previewMerge(cards,query);
            if(linked.membership.size()!=total)throw BatchStore.changed();
            outside=linked.outside;
        }
        return new DissolveTarget(selection.stacks,List.copyOf(cards),total,outside,epoch,revision);
    }

    void dissolveConfirmed(DissolveTarget target)throws IOException{
        synchronized(SidecarManager.LOCK){
            var sql=db.getWritableDatabase();
            var jobs=FileJobs.get(db.context());
            sql.beginTransactionNonExclusive();
            try{
                if(target.epoch!=FileJobs.epoch(db.context())||!target.revision.equals(BrowseIndexCache.revision(db)))
                    throw BatchStore.changed();
                int count=0;
                var members=new ArrayList<Long>(PAGE);
                for(int first=0;first<target.stacks.size();first+=PAGE){
                    var page=target.stacks.subList(first,Math.min(first+PAGE,target.stacks.size()));
                    for(long id:page)if(MOVING.containsKey(id))throw BatchStore.changed();
                    try(Cursor c=sql.rawQuery("SELECT media_id FROM media_stack_items si WHERE stack_id IN ("
                            +marks(page.size())+") AND NOT EXISTS(SELECT 1 FROM review_claim WHERE resource='stack:'||si.stack_id)",
                            args(page))){
                        while(c.moveToNext()){
                            members.add(c.getLong(0));
                            count++;
                            if(members.size()==PAGE){
                                if(jobs.busy(members,target.epoch))throw new IOException("成员已有文件任务");
                                members.clear();
                            }
                        }
                    }
                }
                if(count!=target.total||jobs.busy(members,target.epoch))throw BatchStore.changed();
                clearStacks(sql,target.stacks);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
    }

    void dissolve(Collection<Long> ids) {
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try {
                clearStacks(sql,ids);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
        }
    }

    private static void clearStacks(SQLiteDatabase sql,Collection<Long> ids){
        for(long id:new LinkedHashSet<>(ids)){
            sql.execSQL("UPDATE media SET stack_id=0 WHERE stack_id>0 AND stack_id=?",new Object[]{id});
            sql.delete("media_stacks","id=?",args(List.of(id)));
        }
        LibrarySchema.bumpStackRevision(sql);
    }

    static boolean hasStacks(AppDatabase db) {
        try (Cursor c = db.getReadableDatabase().rawQuery("SELECT 1 FROM media_stacks LIMIT 1", null)) {
            return c.moveToFirst();
        }
    }

    static String key(Models.MediaItem item) {
        return key(item.volume,item.relativePath,item.documentParent,item.path,item.hidden);
    }

    static String key(String storageVolume,String relativePath,String parent,String path,boolean hidden){
        String volume=storageVolume==null?"":storageVolume.toLowerCase(Locale.ROOT);
        String folder=FolderUtils.normalize(relativePath);
        if(!folder.isEmpty()&&!"未分类".equals(folder))return volume+"|"+folder;
        if(parent!=null&&!parent.isEmpty())return volume+"|document|"+parent;
        if(hidden||path==null||path.isEmpty())return volume+"|"+folder;
        return volume+"|path|"+new java.io.File(path).getParent();
    }

    static String[] args(Collection<Long> ids) {
        return ids.stream().map(String::valueOf).toArray(String[]::new);
    }

    static String marks(int count) { return BulkMetadataEdit.marks(count); }

    List<Models.MediaItem> selected(Collection<Long> ids, LibraryQuery query) {
        SmartRule.Sql scope = scope(query);
        boolean insights=query!=null&&LibraryInsights.MODE.equals(query.mode);
        int limit=insights?LibraryInsights.PAGE:PAGE;
        List<Models.MediaItem> result = new ArrayList<>();
        List<Long> ordered = new ArrayList<>(new LinkedHashSet<>(ids));
        for (int offset = 0, page = Math.min(limit, Math.max(1, 999 - scope.args.size()));
                offset < ordered.size(); offset += page) {
            List<Long> part = ordered.subList(offset, Math.min(ordered.size(), offset + page));
            List<String> args = new ArrayList<>(scope.args);
            args.addAll(List.of(args(part)));
            var rows=db.rawMedia("SELECT m.* FROM media m WHERE (" + scope.where + ") AND m.id IN ("
                    + marks(part.size()) + ")", args.toArray(new String[0]), false);
            if(insights&&!LibraryInsights.readablePage(db,rows,new android.os.CancellationSignal()))return List.of();
            result.addAll(rows);
        }
        return result;
    }

    private SmartRule.Sql scope(LibraryQuery query) {
        SmartRule.Sql filter = query!=null && LibraryInsights.MODE.equals(query.mode)
                ? LibraryInsights.pageScope(db,query)
                : query != null && (query.canFoldStacks() || query.matchedStack>0 || "similarImages".equals(query.mode) || "stack".equals(query.mode))
                ? query.whereForIds(db)
                : new SmartRule.Sql("m.deleted=0" + HiddenSql.visibilityClause("m", "all")
                        + HiddenSql.notPending("m"), List.of());
        return new SmartRule.Sql("(" + filter.where + ") AND m.deleted=0 AND m.offline=0 AND m.is_video=0", filter.args);
    }

    boolean canGroup(List<Models.MediaItem> rows) {
        return rows.size() >= 2 && rows.stream().map(StackRepository::key).distinct().count() == 1;
    }

    long group(Collection<Long> ids, LibraryQuery query) throws Exception {
        return group(ids,query,0,null);
    }

    long groupSimilar(Collection<Long> ids,long leader)throws Exception{
        return group(ids,null,leader,null);
    }

    // A stack is a single relationship even when the result page shows only some members.
    record MergeScope(Map<Long,Long> membership,int outside,long epoch,long visibility){}

    MergeScope previewMerge(Collection<Long> ids,LibraryQuery query)throws IOException{
        var rows=selected(ids,query);
        if(rows.size()!=ids.size())throw BatchStore.changed();
        return mergeScope(rows,query);
    }

    private MergeScope mergeScope(List<Models.MediaItem> picked,LibraryQuery query)throws IOException{
        Map<Long,Long> members=new LinkedHashMap<>();
        Set<Long> stacks=new LinkedHashSet<>();
        for(var row:picked){
            members.put(row.id,row.stackId);
            if(row.stackId>0)stacks.add(row.stackId);
        }
        var ordered=new ArrayList<>(stacks);
        int outside=0;
        SmartRule.Sql visible=scope(null),result=scope(query);
        for(int start=0;start<ordered.size();start+=PAGE){
            var part=ordered.subList(start,Math.min(start+PAGE,ordered.size()));
            List<String> params=new ArrayList<>(visible.args);
            params.addAll(result.args);
            params.addAll(List.of(args(part)));
            try(Cursor c=db.getReadableDatabase().rawQuery("SELECT si.media_id,si.stack_id,("+visible.where
                    +"),("+result.where+"),EXISTS(SELECT 1 FROM review_claim WHERE resource='stack:'||si.stack_id)"
                    +" FROM "+MEMBERS+" WHERE si.stack_id IN ("+marks(part.size())+") AND m.deleted=0",
                    params.toArray(new String[0]))){
                while(c.moveToNext()){
                    if(c.getInt(2)==0||c.getInt(4)!=0)throw BatchStore.changed();
                    members.put(c.getLong(0),c.getLong(1));
                    if(c.getInt(3)==0)outside++;
                }
            }
        }
        return new MergeScope(members,outside,FileJobs.epoch(db.context()),
                com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
    }

    long groupConfirmed(Collection<Long> ids,LibraryQuery query,MergeScope confirmed)throws Exception{
        return group(ids,query,0,confirmed);
    }

    private long group(Collection<Long> ids,LibraryQuery query,long leader,MergeScope confirmed)throws Exception{
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try {
                List<Models.MediaItem> picked = selected(ids, query);
                if (picked.size() != new LinkedHashSet<>(ids).size() || !canGroup(picked))
                    throw new IOException("仅支持同目录内堆叠有效图片");
                if(query!=null&&LibraryInsights.MODE.equals(query.mode))BatchStore.requireClosure(sql,picked,0);
                if(confirmed!=null){
                    if(!confirmed.equals(mergeScope(picked,query)))throw BatchStore.changed();
                    long epoch=FileJobs.epoch(db.context());
                    var jobs=FileJobs.get(db.context());
                    var members=new ArrayList<>(confirmed.membership.keySet());
                    for(int i=0;i<members.size();i+=PAGE){
                        var part=members.subList(i,Math.min(i+PAGE,members.size()));
                        if(jobs.busy(part,epoch))throw new IOException("成员已有文件任务");
                    }
                    for(long stack:confirmed.membership.values())if(MOVING.containsKey(stack))throw BatchStore.changed();
                }
                long existing=leader>0 ? verifySimilarBoundary(sql,picked,leader) : 0;
                long stack = existing>0 ? append(sql,existing,picked) : merge(sql,picked);
                LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
                return stack;
            } finally {
                sql.endTransaction();
            }
        }
    }

    long verifySimilarBoundary(SQLiteDatabase sql,List<Models.MediaItem> picked,long leader)throws IOException{
        if(!ImageScope.current(sql)||android.database.DatabaseUtils.longForQuery(sql,
                "SELECT COUNT(*) FROM similar_inherited WHERE run="+ImageSearchIndex.SIMILAR_RUN+" AND leader=?",
                new String[]{Long.toString(leader)})!=0)throw BatchStore.changed();
        long existing=singleStack(picked);
        BatchStore.requireClosure(sql,picked,0);
        Set<Long> pickedIds=new LinkedHashSet<>();
        Set<Long> stacks=new LinkedHashSet<>();
        for(Models.MediaItem image:picked){
            pickedIds.add(image.id);
            if(image.stackId>0)stacks.add(image.stackId);
        }
        Set<Long> selected=new LinkedHashSet<>(pickedIds);
        for(long stack:stacks)for(Models.MediaItem image:allMembers(stack))selected.add(image.id);
        List<Long> checked=new ArrayList<>(selected);
        for(int start=0;start<checked.size();start+=PAGE){
            List<Long> page=checked.subList(start,Math.min(start+PAGE,checked.size()));
            try(Cursor rows=sql.rawQuery("SELECT media_id,leader FROM similar_image_members WHERE run="+ImageSearchIndex.SIMILAR_RUN
                    +" AND media_id IN("+marks(page.size())+")",args(page))){
                Set<Long> matched=new LinkedHashSet<>();
                while(rows.moveToNext()){
                    if(rows.getLong(1)!=leader)throw new IOException("已有版本组包含另一相似组的图片");
                    matched.add(rows.getLong(0));
                }
                for(long id:page)
                    if(pickedIds.contains(id)&&!matched.contains(id))throw new IOException("相似组已变化，请刷新后重试");
            }
        }
        return existing;
    }

    // Only an explicit gallery merge may combine two user-created stacks.
    static long singleStack(List<Models.MediaItem> rows)throws IOException{
        long stack=0;
        for(var row:rows)if(row.stackId>0){
            if(stack!=0&&stack!=row.stackId)
                throw new IOException("涉及多个已有堆叠，请只选一个完整堆叠和要补入的散图");
            stack=row.stackId;
        }
        return stack;
    }

    static long appendTarget(SQLiteDatabase sql,List<Models.MediaItem> rows)throws IOException{
        long stack=singleStack(rows);
        // A re-check of an already assembled stack keeps the original duplicate workflow.
        return stack>0&&rows.stream().anyMatch(m->m.stackId==0)?appendCover(sql,stack):0;
    }

    static long appendCover(SQLiteDatabase sql,long stack)throws IOException{
        if(stack==0)return 0;
        try(Cursor c=sql.rawQuery("SELECT s.cover_media_id FROM media_stacks s "
                +"JOIN media_stack_items i ON i.stack_id=s.id AND i.media_id=s.cover_media_id "
                +"WHERE s.id=? AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=s.id)",
                new String[]{Long.toString(stack)})){
            if(c.moveToFirst())return c.getLong(0);
        }
        throw new IOException("原堆叠或封面已变化，请刷新后再补入");
    }

    private long append(SQLiteDatabase sql,long stack,List<Models.MediaItem> rows)throws IOException{
        // Keep the existing header, member roles and stack-scoped sort preferences.
        // A completed cross-directory request may replay before its receipt is written.
        if(rows.stream().noneMatch(m->m.stackId==0))return stack;
        if(MOVING.containsKey(stack))throw BatchStore.changed();
        appendCover(sql,stack);
        long position=android.database.DatabaseUtils.longForQuery(sql,
                "SELECT MAX(sort_order) FROM media_stack_items WHERE stack_id=?",args(List.of(stack)));
        String scope=CustomOrder.stackScope(stack);
        long custom=android.database.DatabaseUtils.longForQuery(sql,
                "SELECT COALESCE(MAX(position),-1) FROM custom_media_order WHERE scope=?",new String[]{scope});
        try(SQLiteStatement insert=sql.compileStatement(
                "INSERT INTO media_stack_items(media_id,stack_id,role,sort_order) VALUES(?,?,?,?)")){
            insert.bindLong(2,stack);
            for(var row:rows)if(row.stackId==0){
                insert.bindLong(1,row.id);
                insert.bindString(3,losslessWebp(row)?"lossless":"");
                insert.bindLong(4,++position);
                insert.executeInsert();
                if(custom>=0)sql.execSQL("INSERT OR REPLACE INTO custom_media_order(scope,media_id,position) VALUES(?,?,?)",
                        new Object[]{scope,row.id,++custom});
            }
        }
        sql.execSQL("UPDATE media_stacks SET updated_at=? WHERE id=?",new Object[]{System.currentTimeMillis(),stack});
        return stack;
    }

    private long merge(SQLiteDatabase sql, List<Models.MediaItem> picked) throws IOException {
        Map<Long, Models.MediaItem> all = new LinkedHashMap<>();
        Set<Long> prior = new LinkedHashSet<>();
        for (Models.MediaItem row : picked) {
            all.put(row.id, row);
            if (row.stackId > 0) prior.add(row.stackId);
        }
        for (long stack : prior)
            for (Models.MediaItem row : allMembers(stack)) all.putIfAbsent(row.id, row);
        List<Models.MediaItem> rows = new ArrayList<>(all.values());
        if (!canGroup(rows)) throw new IOException("版本组的目录已变化，请刷新后重试");
        if (prior.size()==1) {
            long stack=prior.iterator().next();
            if(picked.stream().allMatch(row -> row.stackId>0))return stack;
            // A folded selection may contain just the representative. Validate the
            // complete live stack inside the merge transaction before appending.
            var visible=scope(null);
            if(android.database.DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM "+MEMBERS
                    +" WHERE si.stack_id="+stack+" AND ("+visible.where+")",
                    visible.args.toArray(new String[0]))!=memberCount(sql,stack))throw BatchStore.changed();
            return append(sql,stack,rows);
        }
        Map<Long, String> roles = new LinkedHashMap<>();
        for (long stack : prior) {
            roles.putAll(roles(sql, stack));
            sql.delete("media_stacks", "id=?", args(List.of(stack)));
        }
        return insert(sql, rows, roles, 0, "version");
    }

    private List<Models.MediaItem> allMembers(long stack) {
        return db.rawMedia("SELECT m.* FROM media_stack_items si JOIN media m ON m.id=si.media_id"
                + " WHERE si.stack_id=? AND m.deleted=0 ORDER BY si.sort_order,m.id", args(List.of(stack)), false);
    }

    private static Map<Long, String> roles(SQLiteDatabase sql, long stack) {
        Map<Long, String> result = new LinkedHashMap<>();
        try (Cursor rows = sql.rawQuery("SELECT media_id,role FROM media_stack_items WHERE stack_id=?", args(List.of(stack)))) {
            while (rows.moveToNext()) result.put(rows.getLong(0), rows.getString(1));
        }
        return result;
    }

    private long insert(SQLiteDatabase sql, List<Models.MediaItem> images, Map<Long, String> previous, long preserve,
                        String kind) {
        Map<Long, String> roles = new LinkedHashMap<>(previous);
        for (Models.MediaItem image : images) {
            if (!roles.containsKey(image.id)) roles.put(image.id, losslessWebp(image) ? "lossless" : "");
        }
        long cover = images.stream().anyMatch(m -> m.id == preserve) ? preserve : primaryId(images,roles);
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("cover_media_id", cover);
        values.put("kind", kind);
        values.put("created_at", now);
        values.put("updated_at", now);
        long stack = sql.insertOrThrow("media_stacks", null, values);
        try (SQLiteStatement insert = sql.compileStatement(
                "INSERT INTO media_stack_items(media_id,stack_id,role,sort_order) VALUES(?,?,?,?)")) {
            for (int i = 0; i < images.size(); i++) {
                Models.MediaItem image = images.get(i);
                insert.bindLong(1, image.id);
                insert.bindLong(2, stack);
                insert.bindString(3, roles.get(image.id));
                insert.bindLong(4, i);
                insert.executeInsert();
            }
        }
        return stack;
    }

    private static long primaryId(List<Models.MediaItem> images,Map<Long,String> roles){
        return images.stream().min(java.util.Comparator
                .comparingLong((Models.MediaItem m) -> m.dateModified>0?m.dateModified:Long.MAX_VALUE)
                .thenComparing(m -> !("image/png".equalsIgnoreCase(m.mime) || "lossless".equals(roles.get(m.id))))
                .thenComparingLong(m -> -(long)m.width*m.height)
                .thenComparingLong(m -> -m.size).thenComparingLong(m -> m.id)).orElseThrow().id;
    }

    record FreshGroup(long leader,long cover,List<Long> members){}

    /** Only for fresh, validated local groups in the caller's short transaction.
     * The standard membership triggers still maintain media.stack_id. */
    long insertFresh(String batch,List<FreshGroup> groups){
        SQLiteDatabase sql=db.getWritableDatabase();
        if(!sql.inTransaction()||groups.isEmpty())throw new IllegalStateException();
        long now=System.currentTimeMillis(),last=0;
        int count=0;
        for(var group:groups)count+=group.members.size();
        if(count>PAGE)throw new IllegalArgumentException();
        // One insert per page. Resolve SQLite's actual generated IDs by cover in this
        // writer transaction rather than assuming the allocated row IDs are contiguous.
        long previous=android.database.DatabaseUtils.longForQuery(sql,
                "SELECT COALESCE(MAX(id),0) FROM media_stacks",null);
        String headers="INSERT INTO media_stacks(cover_media_id,kind,created_at,updated_at) VALUES "
                +String.join(",",java.util.Collections.nCopies(groups.size(),"(?, 'version', ?, ?)"));
        try(SQLiteStatement create=sql.compileStatement(headers)){
            int bind=1;
            for(var group:groups){
                create.bindLong(bind++,group.cover);
                create.bindLong(bind++,now);
                create.bindLong(bind++,now);
            }
            create.execute();
        }
        var byCover=new LinkedHashMap<Long,Long>();
        try(Cursor rows=sql.rawQuery("SELECT cover_media_id,id FROM media_stacks WHERE id>?",
                new String[]{Long.toString(previous)})){
            while(rows.moveToNext())byCover.put(rows.getLong(0),rows.getLong(1));
        }
        if(byCover.size()!=groups.size())throw new android.database.sqlite.SQLiteException("无法核对新堆叠");
        // Join the verified, frozen selection by leader. Only two bindings per group
        // cross the Java/SQLite boundary. Preserve ascending media ID as the stored order.
        String write="INSERT INTO media_stack_items(media_id,stack_id,role,sort_order) "
                +"WITH heads(leader,stack) AS (VALUES "
                +String.join(",",java.util.Collections.nCopies(groups.size(),"(?,?)"))+") "
                +"SELECT s.media,h.stack,'',(SELECT COUNT(*) FROM review_scope prev WHERE prev.batch=s.batch "
                +"AND prev.leader=s.leader AND prev.media<s.media) FROM heads h CROSS JOIN review_scope s "
                +"ON s.batch=? AND s.leader=h.leader";
        try(SQLiteStatement members=sql.compileStatement(write)){
            int bind=1;
            for(var group:groups){
                Long id=byCover.get(group.cover);
                if(id==null||id<=0)throw new android.database.sqlite.SQLiteException("无法核对新堆叠主图");
                last=id;
                members.bindLong(bind++,group.leader);
                members.bindLong(bind++,last);
            }
            members.bindString(bind,batch);
            if(members.executeUpdateDelete()!=count)
                throw new android.database.sqlite.SQLiteException("堆叠成员数量已变化");
        }
        LibrarySchema.bumpStackRevision(sql);
        return last;
    }

    private boolean losslessWebp(Models.MediaItem image) {
        if (!"image/webp".equalsIgnoreCase(image.mime)) return false;
        try {
            Context context = db.context();
            return (ImageTransformEngine.webpFlags(new FileOperations(context), ImageEditStorage.sourceRef(context, image)) & 1) != 0;
        } catch (Exception unavailable) {
            return false;
        }
    }

    record VersionGroup(long id, long cover, List<Models.MediaItem> images) {}

    // Start with the requested stack IDs. A broad album or tag must not drive the page join.
    private static final String MEMBERS = "media_stack_items si CROSS JOIN media m"
            + " ON m.id=si.media_id AND m.stack_id=si.stack_id";
    private static final String ORDERED_MEMBERS = MEMBERS
            + " CROSS JOIN media_stacks stack_group ON stack_group.id=si.stack_id";
    private record ExpansionOrder(String from,String order) {}

    Map<Long,List<Models.MediaItem>> expandedGroups(Collection<Long> stackIds,LibraryQuery source) {
        return orderedMembers(stackIds,source);
    }

    private Map<Long,List<Models.MediaItem>> orderedMembers(Collection<Long> stackIds,LibraryQuery source) {
        if(stackIds.isEmpty())return Map.of();
        SmartRule.Sql visible=scope(source);
        Set<Long> unique=new LinkedHashSet<>(stackIds);
        MediaSort.StackOrders options=MediaSort.stackOrders(db.context(),unique);
        Map<Long,String> customScopes=new HashMap<>();
        for(long id:unique)if("custom".equals(options.forStack(id).sort))customScopes.put(id,CustomOrder.stackScope(id));
        Set<String> available=CustomOrder.existingScopes(db,customScopes.values());
        Map<ExpansionOrder,List<Long>> byOrder=new LinkedHashMap<>();
        ExpansionOrder shared=expansionOrder(options.shared());
        ExpansionOrder custom=null;
        if(!available.isEmpty()){
            LibraryQuery configured=new LibraryQuery();
            configured.sort="custom";
            custom=new ExpansionOrder(shared.from()+" LEFT JOIN custom_media_order co ON co.scope="
                    +CustomOrder.scopeForStackColumn("m.stack_id")+" AND co.media_id=m.id",configured.order());
        }
        for(long id:unique){
            LibraryQuery stack=options.forStack(id);
            String scopeKey=customScopes.get(id);
            ExpansionOrder order=scopeKey!=null&&available.contains(scopeKey)?custom
                    :stack==options.shared()?shared:expansionOrder(stack);
            byOrder.computeIfAbsent(order,key->new ArrayList<>()).add(id);
        }
        Map<Long,List<Models.MediaItem>> result=new LinkedHashMap<>();
        int batch=Math.min(PAGE,Math.max(1,999-visible.args.size()));
        for(var section:byOrder.entrySet()){
            ExpansionOrder order=section.getKey();
            List<Long> ids=section.getValue();
            for(int start=0;start<ids.size();start+=batch){
                List<Long> page=ids.subList(start,Math.min(ids.size(),start+batch));
                List<String> args=new ArrayList<>(visible.args);
                args.addAll(List.of(args(page)));
                String where = " WHERE (" + visible.where + ") AND si.stack_id IN (" + marks(page.size()) + ")"
                        + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=si.stack_id)"
                        + " ORDER BY si.stack_id," + order.order();
                List<Models.MediaItem> rows=db.windowMedia(order.from(),where,args.toArray(new String[0]));
                for(Models.MediaItem member:rows)
                    result.computeIfAbsent(member.stackId,id->new ArrayList<>()).add(member);
            }
        }
        result.values().removeIf(group->group.size()<2);
        return result;
    }

    private static ExpansionOrder expansionOrder(LibraryQuery scope){
        if(!"custom".equals(scope.sort))return new ExpansionOrder(ORDERED_MEMBERS,scope.order());
        LibraryQuery fallback=LibraryQuery.parse(scope.json());
        fallback.sort="modified";
        return new ExpansionOrder(ORDERED_MEMBERS,fallback.order());
    }

    List<VersionGroup> groups(Collection<Long> stackIds, LibraryQuery query) {
        Map<Long,List<Models.MediaItem>> byStack=orderedMembers(stackIds,query);
        Map<Long,Long> cover=new LinkedHashMap<>();
        List<Long> requested=new ArrayList<>(new LinkedHashSet<>(stackIds));
        for(int offset=0;offset<requested.size();offset+=PAGE){
            List<Long> part=requested.subList(offset,Math.min(offset+PAGE,requested.size()));
            try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT id,cover_media_id FROM media_stacks WHERE id IN ("
                    + marks(part.size()) + ")", args(part))) {
                while (rows.moveToNext()) cover.put(rows.getLong(0), rows.getLong(1));
            }
        }
        List<VersionGroup> result = new ArrayList<>();
        for (long stack : requested) {
            List<Models.MediaItem> images = byStack.get(stack);
            if (images != null && images.size() >= 2)
                result.add(new VersionGroup(stack, cover.getOrDefault(stack, 0L), images));
        }
        return result;
    }

    // Read the entire visible set without ORDER BY. Reject stale, duplicate or out-of-scope IDs.
    VersionGroup bindOrdered(long stack,long[] order,LibraryQuery query) {
        if(order==null||order.length<2)return null;
        SmartRule.Sql visible=scope(query);
        List<String> args=new ArrayList<>(visible.args);
        args.add(Long.toString(stack));
        String where=" WHERE ("+visible.where+") AND si.stack_id=?"
                +" AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=si.stack_id)";
        List<Models.MediaItem> rows=db.windowMedia(MEMBERS,where,args.toArray(new String[0]));
        if(rows.size()!=order.length)return null;
        Map<Long,Models.MediaItem> byId=new HashMap<>();
        for(var row:rows)byId.put(row.id,row);
        List<Models.MediaItem> images=new ArrayList<>(order.length);
        for(long id:order){
            var row=byId.remove(id);
            if(row==null)return null;
            images.add(row);
        }
        try(Cursor cursor=db.getReadableDatabase().rawQuery("SELECT cover_media_id FROM media_stacks WHERE id=?",
                new String[]{Long.toString(stack)})){
            return cursor.moveToFirst()?new VersionGroup(stack,cursor.getLong(0),images):null;
        }
    }

    List<Long> expand(Collection<Long> chosen, Collection<Long> stacks, LibraryQuery query) {
        return expand(chosen,stacks,query,()->true);
    }

    List<Long> expand(Collection<Long> chosen,Collection<Long> stacks,LibraryQuery query,
                      java.util.function.BooleanSupplier current) {
        List<Long> stackIds = new ArrayList<>(stacks);
        LinkedHashSet<Long> result = new LinkedHashSet<>();
        SmartRule.Sql scope = scope(query);
        SmartRule.Sql cards = query.whereForIds(db);
        List<Long> wanted = new ArrayList<>(chosen);
        Set<Long> eligible = new LinkedHashSet<>();
        Map<Long,StackSelection.Card> expected=chosen instanceof StackSelection.Targets s
                &&!stacks.isEmpty()&&"globalSearch".equals(query.mode)?s.representatives:Map.of();
        Map<Long,Integer> counts=expected.isEmpty()?null:new HashMap<>();
        int cardPage = Math.min(PAGE, Math.max(1, 999 - cards.args.size()));
        for (int offset = 0; offset < wanted.size(); offset += cardPage) {
            if(!current.getAsBoolean())return List.of();
            List<Long> part = wanted.subList(offset, Math.min(offset + cardPage, wanted.size()));
            List<String> args = new ArrayList<>(cards.args);
            args.addAll(List.of(args(part)));
            try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT m.id,m.stack_id FROM media m WHERE ("
                    + cards.where + ") AND m.deleted=0 AND m.offline=0 AND m.id IN (" + marks(part.size()) + ")",
                    args.toArray(new String[0]))) {
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    var card=expected.get(id);
                    if(card!=null&&card.stack()!=rows.getLong(1))return List.of();
                    eligible.add(id);
                }
            }
        }
        if(!expected.isEmpty()&&!eligible.containsAll(expected.keySet()))return List.of();
        for (long id : wanted) if (eligible.contains(id)) result.add(id);
        int page = Math.min(PAGE, Math.max(1, 999 - scope.args.size()));
        for (int offset = 0; offset < stackIds.size(); offset += page) {
            if(!current.getAsBoolean())return List.of();
            List<Long> part = stackIds.subList(offset, Math.min(stackIds.size(), offset + page));
            List<String> args = new ArrayList<>(scope.args);
            args.addAll(List.of(args(part)));
            try (Cursor ids = db.getReadableDatabase().rawQuery("SELECT m.id,si.stack_id FROM " + MEMBERS
                    + " WHERE (" + scope.where + ")"
                    + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=si.stack_id) AND si.stack_id IN ("
                    + marks(part.size()) + ") ORDER BY si.stack_id,si.sort_order,m.id", args.toArray(new String[0]))) {
                while(ids.moveToNext()){
                    result.add(ids.getLong(0));
                    if(counts!=null)counts.merge(ids.getLong(1),1,Integer::sum);
                }
            }
        }
        for(var card:expected.values())if(counts.getOrDefault(card.stack(),0)!=card.count())return List.of();
        return new ArrayList<>(result);
    }

    void covers(Map<Long, Long> chosen, LibraryQuery query) throws IOException {
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try (SQLiteStatement update = sql.compileStatement("UPDATE media_stacks SET cover_media_id=?,updated_at=? WHERE id=?")) {
                List<Models.MediaItem> visible = selected(chosen.values(), query);
                Set<Long> accepted = new LinkedHashSet<>();
                for (Models.MediaItem image : visible)
                    if (Long.valueOf(image.id).equals(chosen.get(image.stackId))) accepted.add(image.stackId);
                if (accepted.size() != chosen.size()) throw new IOException("版本组已变化，请刷新后重试");
                long now = System.currentTimeMillis();
                for (Map.Entry<Long, Long> entry : chosen.entrySet()) {
                    update.bindLong(1, entry.getValue());
                    update.bindLong(2, now);
                    update.bindLong(3, entry.getKey());
                    if (update.executeUpdateDelete() != 1) throw new IOException("版本组已变化");
                }
                if(!chosen.isEmpty()) LibrarySchema.bumpStackDisplayRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
        }
    }

    record MemberTarget(long stack,long leader,String run,int size,long epoch,long visibility){}

    static int memberCount(SQLiteDatabase sql,long stack){
        return (int)android.database.DatabaseUtils.longForQuery(sql,
                "SELECT COUNT(*) FROM media_stack_items WHERE stack_id=?",new String[]{Long.toString(stack)});
    }

    // Removing all but one releases the last member via a trigger. Use the same check for
    // the confirmation and again in the transaction, as the last member may have changed.
    void checkRemainder(Set<Long> picked,LibraryQuery query,MemberTarget target)throws IOException{
        if(target.size!=picked.size()+1)return;
        long last=0;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT media_id FROM media_stack_items WHERE stack_id=?",
                new String[]{Long.toString(target.stack)})){
            if(c.getCount()!=target.size)throw BatchStore.changed();
            while(c.moveToNext()){
                long id=c.getLong(0);
                if(picked.contains(id))continue;
                if(last!=0)throw BatchStore.changed();
                last=id;
            }
        }
        if(last==0)throw BatchStore.changed();
        if(LibraryInsights.MODE.equals(query.mode)&&selected(List.of(last),query).isEmpty())
            throw new IOException("剩余成员不在当前统计范围，请回到原堆叠处理");
        if(query.checkMediaGrants){
            var member=db.getMedia(last);
            if(member==null||!LibraryInsights.readablePage(db,List.of(member),new android.os.CancellationSignal()))
                throw new IOException("剩余成员没有访问权限，请重新授权后再处理");
        }
        if(FileJobs.get(db.context()).busy(List.of(last),target.epoch))throw new IOException("剩余成员已有文件任务");
    }

    // The visible selection is authoritative, never expand it via the whole-stack preference.
    void removeMembers(List<Long> ids,LibraryQuery query,MemberTarget target)throws Exception{
        synchronized(SidecarManager.LOCK){
            var sql=db.getWritableDatabase();
            var picked=new LinkedHashSet<>(ids);
            if(ids instanceof ShuffleGrant&&target.size()==picked.size()+1)
                throw ShuffleGrant.incomplete();
            boolean similar=target.run!=null;
            if(query.similarClusters()!=similar||ids.isEmpty()||MOVING.containsKey(target.stack)
                    ||ids instanceof StackSelection.Targets||picked.size()!=ids.size()
                    ||target.epoch!=FileJobs.epoch(db.context())
                    ||target.visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision())
                throw BatchStore.changed();
            var jobs=FileJobs.get(db.context());
            for(int first=0;first<ids.size();first+=PAGE){
                if(jobs.busy(ids.subList(first,Math.min(first+PAGE,ids.size())),target.epoch))
                    throw new IOException("成员已有文件任务");
            }
            sql.beginTransactionNonExclusive();
            try(SQLiteStatement remove=sql.compileStatement(
                    "DELETE FROM media_stack_items WHERE stack_id=? AND media_id=?")){
                if((target.run!=null&&!target.run.equals(BatchStore.run(sql)))||memberCount(sql,target.stack)!=target.size
                        ||android.database.DatabaseUtils.longForQuery(sql,
                        "SELECT COUNT(*) FROM review_claim WHERE resource=?",new String[]{"stack:"+target.stack})!=0)
                    throw BatchStore.changed();
                checkRemainder(picked,query,target);
                // Recheck the displayed subset once, before the first delete can change its status.
                boolean insights=LibraryInsights.MODE.equals(query.mode);
                var scope=insights?null:similar?query.where(db):query.whereForIds(db);
                String from=similar?query.from(List.of(target.leader),false):query.from();
                for(int first=0;first<ids.size();first+=PAGE){
                    var page=ids.subList(first,Math.min(first+PAGE,ids.size()));
                    if(insights){
                        var current=selected(page,query);
                        if(current.size()!=page.size()||current.stream().anyMatch(m->m.stackId!=target.stack))
                            throw BatchStore.changed();
                        continue;
                    }
                    var args=new ArrayList<>(scope.args);
                    args.add(Long.toString(target.stack));
                    for(long id:page)args.add(Long.toString(id));
                    long count=android.database.DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM "+from
                            +" WHERE ("+scope.where+") AND m.stack_id=? AND m.id IN ("+marks(page.size())+")",
                            args.toArray(new String[0]));
                    if(count!=page.size())throw BatchStore.changed();
                }
                remove.bindLong(1,target.stack);
                for(long id:ids){
                    remove.bindLong(2,id);
                    remove.executeUpdateDelete(); // The removal trigger also releases a last singleton.
                }
                LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
    }

    void remove(Collection<Long> ids, LibraryQuery query) {
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try {
                for (Models.MediaItem image : selected(ids, query))
                    sql.delete("media_stack_items", "media_id=?", args(List.of(image.id)));
                LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
        }
    }

    // sidecar_key is already indexed by volume, normalized directory and case-folded basename.
    // Directory identity still distinguishes root files and document providers that share a display path.
    private record ScanName(String sidecar,String directory){
        static ScanName of(String volume,String folder,String parent,String path,String name){
            return new ScanName(LibrarySchema.key(volume,folder,name),key(volume,folder,parent,path,false));
        }
        static ScanName of(Models.MediaItem item){
            return of(item.volume,item.relativePath,item.documentParent,item.path,item.name);
        }
    }

    static final class ScanNames {
        final TransferVisibility transfers;
        final java.util.function.BooleanSupplier stopped;
        private final Set<ScanName> changed=new LinkedHashSet<>();

        ScanNames(TransferVisibility transfers,java.util.function.BooleanSupplier stopped){
            this.transfers=transfers;
            this.stopped=stopped;
        }
        void add(Models.MediaItem row){
            if(!row.video&&!row.hidden&&!row.offline&&!transfers.protects(row.id))
                add(row.volume,row.relativePath,row.documentParent,row.path,row.name);
        }
        void add(String volume,String folder,String parent,String path,String name){
            if(volume!=null&&name!=null&&name.lastIndexOf('.')>0&&!NaturalNames.extension(name).isEmpty())
                changed.add(ScanName.of(volume,folder,parent,path,name));
        }
        void beforeOffline(SQLiteDatabase sql,List<Long> ids){
            try(Cursor rows=sql.rawQuery("SELECT m.volume,m.relative_path,m.document_parent,m.path,m.name FROM media m"
                    +" WHERE m.id IN("+marks(ids.size())+") AND "+PAIR_VISIBLE,args(ids))){
                while(rows.moveToNext())add(rows.getString(0),rows.getString(1),rows.getString(2),rows.getString(3),rows.getString(4));
            }
        }
    }

    private static final String PAIR_VISIBLE="m.deleted=0 AND m.offline=0 AND m.is_video=0 AND m.excluded=0"
            +" AND m.hidden=0 AND m.extension<>''"+HiddenSql.notPending("m");

    int groupChangedNames(ScanNames scan)throws Exception{
        if(scan.changed.isEmpty())return 0;
        List<String> keys=scan.changed.stream().map(ScanName::sidecar).distinct().collect(java.util.stream.Collectors.toList());
        int count=0;
        for(int start=0;start<keys.size()&&!scan.stopped.getAsBoolean();start+=PAGE){
            List<String> part=keys.subList(start,Math.min(start+PAGE,keys.size()));
            String duplicates="SELECT m.sidecar_key FROM media m INDEXED BY idx_media_sidecar WHERE m.sidecar_key IN ("
                    +marks(part.size())+") AND "+PAIR_VISIBLE+" GROUP BY m.sidecar_key"
                    +" HAVING COUNT(DISTINCT lower(m.extension))>=2 AND (MIN(m.stack_id)=0 OR MIN(m.stack_id)<>MAX(m.stack_id))";
            String query="SELECT m.* FROM media m INDEXED BY idx_media_sidecar WHERE m.sidecar_key IN ("
                    +duplicates+") AND "+PAIR_VISIBLE;
            Map<ScanName,List<Long>> groups=new LinkedHashMap<>();
            for(Models.MediaItem row:db.rawMedia(query,part.toArray(new String[0]),false)){
                ScanName name=ScanName.of(row);
                if(scan.changed.contains(name))groups.computeIfAbsent(name,k->new ArrayList<>()).add(row.id);
            }
            if(!groups.isEmpty())count+=groupCandidates(new ArrayList<>(groups.values()),null,scan);
        }
        return count;
    }

    // Recheck exact names under the write lock. A partial hit on an existing stack must not
    // drag hidden, offline, unrelated or in-flight members into an automatic merge.
    private static boolean canPair(SQLiteDatabase sql,List<Models.MediaItem> rows,ScanNames scan){
        ScanName name=ScanName.of(rows.get(0));
        if(!scan.changed.contains(name))return false;
        Set<String> formats=new LinkedHashSet<>();
        Map<Long,Integer> previous=new HashMap<>();
        for(Models.MediaItem item:rows){
            if(item.hidden||scan.transfers.protects(item.id)||!name.equals(ScanName.of(item)))return false;
            String ext=NaturalNames.extension(item.name);
            if(ext.isEmpty())return false;
            formats.add(ext);
            if(item.stackId>0)previous.merge(item.stackId,1,Integer::sum);
        }
        if(formats.size()<2||previous.containsValue(rows.size()))return false;
        for(var entry:previous.entrySet()){
            long stack=entry.getKey();
            if(MOVING.containsKey(stack))return false;
            try(Cursor members=sql.rawQuery("SELECT COUNT(*) FROM media_stack_items WHERE stack_id=?"
                    +" AND NOT EXISTS(SELECT 1 FROM review_claim WHERE resource=?)",new String[]{""+stack,"stack:"+stack})){
                if(!members.moveToFirst()||members.getInt(0)!=entry.getValue())return false;
            }
        }
        return true;
    }

    List<List<Long>> sameNameCandidates() {
        String visible = "m.deleted=0 AND m.offline=0 AND m.is_video=0 AND m.excluded=0"
                + HiddenSql.visibilityClause("m", "all") + HiddenSql.notPending("m");
        String stem = "lower(substr(m.name,1,length(m.name)-length(m.extension)-1))";
        String grouped = "SELECT lower(m.volume) volume,m.folder_key," + stem + " stem"
                + " FROM media m WHERE " + visible + " AND m.extension<>''"
                + " GROUP BY lower(m.volume),m.folder_key," + stem + " HAVING COUNT(DISTINCT lower(m.extension))>=2"
                + " AND (MIN(m.stack_id)<>MAX(m.stack_id) OR MIN(m.stack_id)=0)";
        String select = "SELECT m.* FROM media m JOIN (" + grouped + ") g"
                + " ON lower(m.volume)=g.volume AND m.folder_key=g.folder_key AND " + stem + "=g.stem WHERE " + visible;
        Map<String, List<Models.MediaItem>> groups = new LinkedHashMap<>();
        for (Models.MediaItem image : db.rawMedia(select, null, false))
            groups.computeIfAbsent(key(image) + "|" + SidecarManager.baseName(image.name).toLowerCase(Locale.ROOT),
                    ignored -> new ArrayList<>()).add(image);
        List<List<Long>> result = new ArrayList<>();
        for (List<Models.MediaItem> images : groups.values()) {
            if (images.stream().map(image -> NaturalNames.extension(image.name).toLowerCase(Locale.ROOT)).distinct().count() >= 2)
                result.add(images.stream().map(image -> image.id).collect(java.util.stream.Collectors.toList()));
        }
        return result;
    }

    int groupCandidates(List<List<Long>> groups, TaskUi.Progress progress) throws Exception {
        return groupCandidates(groups,progress,null);
    }

    private int groupCandidates(List<List<Long>> groups,TaskUi.Progress progress,ScanNames scan)throws Exception{
        LibraryQuery visible=scan==null?null:new LibraryQuery();
        synchronized (SidecarManager.LOCK) {
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try {
                int count = 0;
                for (List<Long> group : groups) {
                    if (progress != null && progress.cancelled) break;
                    if(scan!=null&&scan.stopped.getAsBoolean())break;
                    List<Models.MediaItem> rows = selected(group, visible);
                    if (rows.size()!=group.size()||!canGroup(rows)) continue;
                    if(scan!=null&&!canPair(sql,rows,scan))continue;
                    merge(sql, rows);
                    count++;
                }
                if(count>0) LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
                return count;
            } finally {
                sql.endTransaction();
            }
        }
    }

    void groupCopies(String task,FileJobs jobs) throws Exception {
        Map<String,List<Long>> copies=new LinkedHashMap<>();
        int[] after={-1};
        while(true){
            Map<Long,String> page=jobs.copiedPage(task,after);
            if(page.isEmpty())break;
            try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT media_id,payload FROM file_journal"
                    +" WHERE media_id IN ("+marks(page.size())+") AND operation='COPY' AND status='COMPLETE'"
                    +" AND instr(payload,'\"copyTask\"')>0 ORDER BY id",args(page.keySet()))){
                while(rows.moveToNext()){
                    org.json.JSONObject data=new org.json.JSONObject(rows.getString(1));
                    if(!task.equals(data.optString("copyTask"))
                            ||!page.get(rows.getLong(0)).equals(data.optString("taskItem")))continue;
                    long source=data.optLong("copyStack"), id=data.optLong("copyId");
                    if(source>0&&id>0)copies.computeIfAbsent(source+"|"+data.optString("copyFolder"),
                            ignored->new ArrayList<>()).add(id);
                }
            }
        }
        groupCandidates(new ArrayList<>(copies.values()),null);
    }

    void reconcile() {
        SQLiteDatabase sql = db.getWritableDatabase();
        try (Cursor check = sql.rawQuery("SELECT 1 FROM stack_reconcile LIMIT 1", null)) {
            if (!check.moveToFirst()) return;
        }
        synchronized (SidecarManager.LOCK) {
            sql.beginTransactionNonExclusive();
            try {
                List<long[]> dirty = new ArrayList<>();
                try (Cursor stacks = sql.rawQuery("SELECT s.id,s.cover_media_id,s.kind='variant' FROM stack_reconcile r"
                        + " JOIN media_stacks s ON s.id=r.stack_id", null)) {
                    while (stacks.moveToNext())
                        if (!MOVING.containsKey(stacks.getLong(0)))
                            dirty.add(new long[]{stacks.getLong(0), stacks.getLong(1), stacks.getLong(2)});
                }
                for (long[] stack : dirty) {
                    Map<String, List<Models.MediaItem>> parts = new LinkedHashMap<>();
                    for (Models.MediaItem item : allMembers(stack[0]))
                        parts.computeIfAbsent(key(item), ignored -> new ArrayList<>()).add(item);
                    sql.delete("stack_reconcile","stack_id=?",args(List.of(stack[0])));
                    if (parts.size() <= 1) continue;
                    Map<Long, String> roles = roles(sql, stack[0]);
                    sql.delete("media_stacks", "id=?", args(List.of(stack[0])));
                    for (List<Models.MediaItem> rows : parts.values())
                        if (rows.size() >= 2) insert(sql, rows, roles, stack[1], stack[2] == 1 ? "variant" : "version");
                }
                if(!dirty.isEmpty()) LibrarySchema.bumpStackRevision(sql);
                sql.setTransactionSuccessful();
            } finally {
                sql.endTransaction();
            }
        }
    }

    static final String EXTRA_CHANGE_SOURCE = "com.animeshelf.app.extra.STACK_CHANGE_SOURCE";

    static void changed(Context context) { changed(context, 0L); }

    static void changed(Context context, long source) {
        Intent change = new Intent(context.getPackageName() + ".FILES_CHANGED").setPackage(context.getPackageName());
        if (source != 0L) change.putExtra(EXTRA_CHANGE_SOURCE, source);
        context.sendBroadcast(change);
    }
}
