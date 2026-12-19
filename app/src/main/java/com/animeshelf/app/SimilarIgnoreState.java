package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** The original decisions are authoritative. Only the effective group flags are tied to a run. */
public final class SimilarIgnoreState {
    private SimilarIgnoreState(){}

    public static void install(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS similar_inherited("
                +"run TEXT NOT NULL,leader INTEGER NOT NULL,PRIMARY KEY(run,leader)) WITHOUT ROWID");
        // MenuCounts watches signature changes and inserts/deletes. A receipt replacement
        // changing just the timestamp must also invalidate an open confirmation.
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS ignore_receipt_change AFTER UPDATE OF created_at "
                +"ON similar_ignored_groups WHEN OLD.created_at<>NEW.created_at AND OLD.signature=NEW.signature "
                +"BEGIN UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='menu_ignore'; END");
    }

    public static String ignored(String run,String leader){
        return "EXISTS(SELECT 1 FROM similar_inherited si_hit WHERE si_hit.run="+run
                +" AND si_hit.leader="+leader+")";
    }

    public static String restrictToMedia(String signature,long[] allIds){
        return IgnoreCoverage.restrict(signature,allIds,null);
    }

    static long revision(SQLiteDatabase sql){
        return DatabaseUtils.longForQuery(sql,
                "SELECT COALESCE((SELECT value FROM library_settings WHERE key='menu_ignore'),0)",null);
    }

    private static void check(BooleanSupplier stopped)throws InterruptedException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedException();
    }

    private static long[] allMedia(SQLiteDatabase sql,BooleanSupplier stopped)throws InterruptedException{
        try(var rows=sql.rawQuery("SELECT id FROM media ORDER BY id",null)){
            long[] ids=new long[rows.getCount()];
            int n=0;
            while(rows.moveToNext()){
                if((n&1023)==0)check(stopped);
                if(n==ids.length)throw new IllegalStateException("图库已变化");
                ids[n++]=rows.getLong(0);
            }
            if(n!=ids.length)throw new IllegalStateException("图库已变化");
            return ids;
        }
    }

    private record Reduced(String original,String kept,long created){}
    public static final class Prepared {
        private final String run,prior;
        private final long revision;
        private final long[] ids;
        private final BitSet hits=new BitSet();
        private final List<Reduced> changes=new ArrayList<>();
        private Prepared(SQLiteDatabase sql,String run,long[] ids){
            prior=BatchStore.run(sql);
            revision=revision(sql);
            this.run=run;
            this.ids=ids;
        }
    }

    /** Run after final replay. No writes or grouping changes occur during the history scan. */
    public static Prepared prepare(SQLiteDatabase sql,String run,long[] ids,long[] leaders,int count,
                                   BooleanSupplier stopped)throws InterruptedException{
        check(stopped);
        Prepared out=new Prepared(sql,run,ids);
        try(var rows=sql.rawQuery("SELECT signature,created_at FROM similar_ignored_groups",null)){
            if(!rows.moveToFirst())return out;
            var coverage=new IgnoreCoverage(ids,leaders,count);
            long[] all=null;
            do{
                check(stopped);
                String signature=rows.getString(0);
                coverage.accumulate(signature,null,out.hits);
                // Missing from this run does not imply deletion. Consult the unfiltered table
                // only if we actually encounter an ID absent from the run.
                if(coverage.outside){
                    if(all==null)all=allMedia(sql,stopped);
                    String kept=restrictToMedia(signature,all);
                    if(!signature.equals(kept))out.changes.add(new Reduced(signature,kept,rows.getLong(1)));
                }
            }while(rows.moveToNext());
        }
        return out;
    }

    /** Called in the same transaction which swaps the active run. */
    public static boolean publish(SQLiteDatabase sql,Prepared p,BooleanSupplier stopped)throws InterruptedException{
        check(stopped);
        if(p.revision!=revision(sql)||!p.prior.equals(BatchStore.run(sql)))return false;
        if(!p.changes.isEmpty()){
            try(var update=sql.compileStatement("UPDATE OR IGNORE similar_ignored_groups SET signature=?"
                        +" WHERE signature=? AND created_at=?");
                var remove=sql.compileStatement("DELETE FROM similar_ignored_groups WHERE signature=? AND created_at=?")){
                for(var change:p.changes){
                    check(stopped);
                    if(change.kept!=null){
                        update.bindString(1,change.kept);
                        update.bindString(2,change.original);
                        update.bindLong(3,change.created);
                        if(update.executeUpdateDelete()==1)continue;
                    }
                    // Fewer than two survivors, or a collision with an existing receipt.
                    remove.bindString(1,change.original);
                    remove.bindLong(2,change.created);
                    if(remove.executeUpdateDelete()!=1)return false;
                }
            }
        }
        var page=new ArrayList<Long>(StackRepository.PAGE);
        for(int i=p.hits.nextSetBit(0);i>=0;i=p.hits.nextSetBit(i+1)){
            page.add(p.ids[i]);
            if(page.size()==StackRepository.PAGE){
                check(stopped);
                mark(sql,p.run,page);
                page.clear();
            }
        }
        mark(sql,p.run,page);
        return true;
    }

    static void mark(SQLiteDatabase sql,String run,Collection<Long> leaders){
        if(leaders.isEmpty())return;
        // Bind the shared run once. Leaders are positive primitive IDs from the matcher,
        // never text from a signature or a user-provided SQL fragment.
        StringBuilder values=new StringBuilder(leaders.size()*16);
        for(long leader:leaders){
            if(leader<=0)throw new IllegalArgumentException("分组编号无效");
            if(values.length()>0)values.append(',');
            values.append("(?1,").append(leader).append(')');
        }
        sql.execSQL("INSERT OR IGNORE INTO similar_inherited(run,leader) VALUES "+values,new Object[]{run});
    }

    /** Read the raw membership, not the currently visible or filename-filtered projection. */
    private static IgnoreCoverage current(SQLiteDatabase sql,String run)throws IOException{
        try(var c=sql.rawQuery("SELECT media_id,leader FROM similar_image_members WHERE run=? ORDER BY media_id",
                new String[]{run})){
            int n=c.getCount();
            long[] ids=new long[n],leaders=new long[n];
            int i=0;
            while(c.moveToNext()){
                if(i==n)throw BatchStore.changed();
                ids[i]=c.getLong(0);
                leaders[i++]=c.getLong(1);
            }
            if(i!=n)throw BatchStore.changed();
            return new IgnoreCoverage(ids,leaders,n);
        }
    }

    /** One review of all receipts for the whole selection. Unaffected children supported by
     * another receipt remain marked. Only an explicit cancellation needs to find the parents. */
    public static final class Removal {
        final long revision,epoch;
        final StackScopeState.Inputs request;
        final String run;
        final Map<String,Long> records=new LinkedHashMap<>();
        private final int selected;
        private final BitSet related=new BitSet();
        private boolean inherited;
        private long[] cleared=new long[0];
        long undoRevision=-1;
        private Removal(long revision,String run,long epoch,StackScopeState.Inputs request,int selected){
            this.revision=revision;
            this.run=run;
            this.epoch=epoch;
            this.request=request;
            this.selected=selected;
        }
        public int groups(){return selected;}
        public int sources(){return records.size();}
        public int media(){return related.cardinality();}
        public boolean needsConfirmation(){return inherited;}
    }

    static Removal preview(SQLiteDatabase sql,Map<Long,String> chosen,long revision,String run,
                           long epoch,StackScopeState.Inputs request)throws IOException{
        var result=new Removal(revision,run,epoch,request,chosen.size());
        if(chosen.isEmpty())return result;
        var coverage=current(sql,run);
        var targets=new BitSet();
        for(long leader:chosen.keySet()){
            int i=Arrays.binarySearch(coverage.ids,leader);
            if(i<0)throw BatchStore.changed();
            targets.set(i);
        }
        var selected=new java.util.HashSet<>(chosen.values());
        var remaining=new BitSet();
        long[] all=null;
        try(var rows=sql.rawQuery("SELECT signature,created_at FROM similar_ignored_groups",null)){
            while(rows.moveToNext()){
                String signature=rows.getString(0);
                if(coverage.accumulate(signature,targets,remaining)){
                    result.records.put(signature,rows.getLong(1));
                    if(!selected.contains(signature))result.inherited=true;
                }
            }
        }
        if(result.records.isEmpty()||remaining.intersects(targets))throw BatchStore.changed();
        if(result.inherited){
            try{all=allMedia(sql,()->false);}
            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw BatchStore.changed();}
            for(String signature:result.records.keySet())IgnoreCoverage.restrict(signature,all,result.related);
        }
        result.cleared=cleared(sql,run,coverage.ids,remaining);
        return result;
    }

    private static long[] cleared(SQLiteDatabase sql,String run,long[] ids,BitSet remaining){
        try(var hits=sql.rawQuery("SELECT leader FROM similar_inherited WHERE run=?",new String[]{run})){
            long[] reset=new long[hits.getCount()];
            int n=0;
            while(hits.moveToNext()){
                long leader=hits.getLong(0);
                int i=Arrays.binarySearch(ids,leader);
                if(i<0||!remaining.get(i)){
                    if(n==reset.length)throw new IllegalStateException("忽略状态已变化");
                    reset[n++]=leader;
                }
            }
            return Arrays.copyOf(reset,n);
        }
    }

    /** A just-added receipt may already have been split by a refresh. Re-evaluate against
     * the active run and leave any other covering decisions in force. */
    static long[] undoTargets(SQLiteDatabase sql,String run,Map<String,Long> added)throws IOException{
        var coverage=current(sql,run);
        var remaining=new BitSet();
        try(var rows=sql.rawQuery("SELECT signature,created_at FROM similar_ignored_groups",null)){
            while(rows.moveToNext()){
                String signature=rows.getString(0);
                Long stamp=added.get(signature);
                if(stamp==null||stamp!=rows.getLong(1))coverage.accumulate(signature,null,remaining);
            }
        }
        return cleared(sql,run,coverage.ids,remaining);
    }

    static void change(SQLiteDatabase sql,Removal removal,boolean undo)throws IOException{
        if(undo){
            try(var insert=sql.compileStatement("INSERT INTO similar_ignored_groups(signature,created_at) VALUES(?,?)")){
                for(var entry:removal.records.entrySet()){
                    insert.bindString(1,entry.getKey());
                    insert.bindLong(2,entry.getValue());
                    insert.executeInsert();
                }
            }
            alter(sql,removal.run,removal.cleared,true);
        }else{
            if(remove(sql,removal.records)!=removal.records.size())throw BatchStore.changed();
            alter(sql,removal.run,removal.cleared,false);
            removal.undoRevision=revision(sql);
        }
    }

    static int remove(SQLiteDatabase sql,Map<String,Long> records){
        int count=0;
        try(var delete=sql.compileStatement("DELETE FROM similar_ignored_groups WHERE signature=? AND created_at=?")){
            for(var entry:records.entrySet()){
                delete.bindString(1,entry.getKey());
                delete.bindLong(2,entry.getValue());
                count+=delete.executeUpdateDelete();
            }
        }
        return count;
    }

    static void alter(SQLiteDatabase sql,String run,long[] leaders,boolean add){
        for(int start=0;start<leaders.length;start+=StackRepository.PAGE){
            int end=Math.min(start+StackRepository.PAGE,leaders.length);
            List<Long> page=new ArrayList<>(end-start);
            for(int i=start;i<end;i++)page.add(leaders[i]);
            if(add)mark(sql,run,page);
            else sql.delete("similar_inherited","run=? AND leader IN ("+android.text.TextUtils.join(",",page)+")",
                    new String[]{run});
        }
    }
}
