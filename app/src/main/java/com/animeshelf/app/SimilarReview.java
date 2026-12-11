package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Similar groups are identified by their sorted member IDs across index generations. */
public final class SimilarReview {
    public record Group(long leader,String signature,List<Long> members,List<Long> selected,boolean ignored){}
    public record StackResult(Group group,long newStack,boolean crossDirectory){}
    private final AppDatabase db;
    private final Context context;

    public SimilarReview(Context context){
        this.context=context.getApplicationContext();
        db=AppDatabase.get(context);
    }

    static String eligible(String filter){
        return AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE
                +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m",filter)
                +com.animeshelf.app.hidden.HiddenSql.notPending("m");
    }

    static String clusterSql(String filter,Collection<Long> leaders,boolean pendingOnly){
        String restrict=leaders.isEmpty()?"":" AND p.leader IN("
                +leaders.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","))+")";
        String source="SELECT p.leader,p.media_id,m.date_modified,m.stack_id"
                +" FROM similar_image_members p JOIN media m ON m.id=p.media_id"
                +" WHERE p.run="+ImageSearchIndex.SIMILAR_RUN+restrict+" AND "+eligible(filter);
        // Fixed-width numeric fields preserve newest-date and highest-ID precedence in one aggregate.
        String representative="CAST(substr(MAX(printf('%020d:%020d',"
                +"CASE WHEN date_modified>0 THEN date_modified ELSE 0 END,media_id)),22) AS INTEGER) representative";
        if(!pendingOnly)return "SELECT leader,"+representative+" FROM ("+source+") GROUP BY leader HAVING COUNT(*)>=2";

        String ordered=source+" ORDER BY p.leader,p.media_id LIMIT -1";
        return "SELECT signatures.*, (NOT (low_stack>0 AND low_stack=high_stack) AND ig.signature IS NULL) pending"
                +" FROM (SELECT leader,"+representative+",group_concat(media_id) signature,"
                +" MIN(stack_id) low_stack,MAX(stack_id) high_stack FROM ("+ordered+")"
                +" GROUP BY leader HAVING COUNT(*)>=2) signatures"
                +" LEFT JOIN similar_ignored_groups ig ON ig.signature=signatures.signature";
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
            try(Cursor c=sql.rawQuery("SELECT p.leader,p.media_id FROM similar_image_members p JOIN media m ON m.id=p.media_id"
                    +" WHERE p.run="+ImageSearchIndex.SIMILAR_RUN+" AND "+eligible(scope.filter)
                    +" AND p.leader IN("+StackRepository.marks(page.size())+") ORDER BY p.leader,p.media_id",StackRepository.args(page))){
                while(c.moveToNext())members.computeIfAbsent(c.getLong(0),k->new ArrayList<>()).add(c.getLong(1));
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
                if(!picked.isEmpty())groups.add(new Group(entry.getKey(),entry.getValue(),List.copyOf(all),
                        List.copyOf(picked),ignored.contains(entry.getValue())));
            }
        }
        return groups;
    }

    public Map<String,Long> ignore(Collection<Group> groups){
        SQLiteDatabase sql=db.getWritableDatabase();
        Map<String,Long> added=new LinkedHashMap<>();
        sql.beginTransactionNonExclusive();
        try{
            long time=System.currentTimeMillis();
            for(Group group:groups){
                android.content.ContentValues row=new android.content.ContentValues();
                row.put("signature",group.signature());
                row.put("created_at",time);
                if(sql.insertWithOnConflict("similar_ignored_groups",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1)
                    added.put(group.signature(),time);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        return added;
    }

    public void undoIgnore(Map<String,Long> added){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            for(var entry:added.entrySet())sql.delete("similar_ignored_groups","signature=? AND created_at=?",
                    new String[]{entry.getKey(),entry.getValue().toString()});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    public void unignore(Group group){
        db.getWritableDatabase().delete("similar_ignored_groups","signature=?",new String[]{group.signature()});
    }

    public int ignoredCount(){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM similar_ignored_groups",null)){
            return c.moveToFirst()?c.getInt(0):0;
        }
    }

    public void resetIgnored(){db.getWritableDatabase().delete("similar_ignored_groups",null,null);}

    public StackResult stack(Group group,LibraryQuery scope)throws Exception{
        synchronized(SidecarManager.LOCK){
            List<Group> current=loadGroups(List.of(group.leader()),scope,new HashSet<>(group.selected()));
            if(current.size()!=1||!current.get(0).signature().equals(group.signature()))
                throw new IOException("相似组已变化，请刷新后重试");
            StackRepository repo=new StackRepository(db);
            List<Models.MediaItem> rows=repo.selected(group.selected(),null);
            if(rows.size()!=group.selected().size()||rows.size()<2)throw new IOException("请在同一相似组内选择至少两张有效图片");
            if(!repo.canGroup(rows))return new StackResult(group,0,true);
            boolean fresh=rows.stream().allMatch(m->m.stackId==0);
            long stack=repo.groupSimilar(group.selected(),group.leader());
            return new StackResult(group,fresh?stack:0,false);
        }
    }

    public void undoStack(StackResult result){
        synchronized(SidecarManager.LOCK){
            StackRepository repo=new StackRepository(db);
            var groups=repo.groups(List.of(result.newStack()),null);
            if(groups.size()==1&&new HashSet<>(result.group().selected()).equals(
                    new HashSet<>(groups.get(0).images().stream().map(m->m.id).collect(java.util.stream.Collectors.toList()))))
                repo.dissolve(List.of(result.newStack()));
        }
        stacksChanged();
    }

    public void stacksChanged(){StackRepository.changed(context);}
}
