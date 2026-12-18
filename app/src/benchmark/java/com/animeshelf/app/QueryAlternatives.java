package com.animeshelf.app;

import android.database.CursorWindow;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteCursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** Android-only planner experiments. No DDL or SQL for choosing a path belongs to user libraries. */
final class QueryAlternatives {
    record Plan(String name,String sql,boolean large,String... args) {}
    private static final int RUNS=5;
    private static final String LIVE="m.deleted=0 AND m.excluded=0 AND m.offline=0 AND m.hidden=0"
            +com.animeshelf.app.hidden.HiddenSql.pendingExclusion("m");
    private static final String TAIL=" ORDER BY m.date_modified DESC,m.id DESC";
    private final SQLiteDatabase sql;
    private final Consumer<String> out;
    private final AppDatabase db;
    private final int count;
    private final java.util.Map<String,Long> digests=new java.util.HashMap<>();

    QueryAlternatives(AppDatabase db,int count,Consumer<String> out) {
        this.db=db;
        this.sql=db.getWritableDatabase();
        this.out=out;
        this.count=count;
    }

    void run() {
        // The database has already passed SyntheticLibrary's ownership and consistency checks.
        // No transaction commits. Restore the product indexes even when an assertion fails.
        String before=DatabaseUtils.stringForQuery(sql,"SELECT sql FROM sqlite_master WHERE name='idx_media_live_modified'",null);
        String stackIndex=DatabaseUtils.stringForQuery(sql,"SELECT sql FROM sqlite_master WHERE name='idx_media_stack'",null);
        for (String group:List.of("original","cover","hidden","partial")) {
            sql.beginTransactionNonExclusive();
            try {
                sql.execSQL("DROP INDEX idx_media_live_modified");
                sql.execSQL("DROP INDEX idx_media_stack");
                long first=allocatedBytes();
                long start=SystemClock.elapsedRealtime();
                String suffix=switch(group) {
                    case "original" -> "";
                    case "cover" -> ",hidden,stack_id";
                    default -> ",hidden";
                };
                sql.execSQL("CREATE INDEX idx_media_live_modified ON media(deleted,excluded,offline,date_modified DESC,id DESC"+suffix+")");
                sql.execSQL("CREATE INDEX idx_media_stack ON media(stack_id"
                        +(group.equals("partial")?",deleted,excluded,offline,hidden,date_modified":"")+") WHERE stack_id>0");
                out.accept("ddl group="+group+" bytes="+(allocatedBytes()-first)+" ms="+(SystemClock.elapsedRealtime()-start));
                measureScans(group);
                measureUpdates(group);
            } finally {
                sql.endTransaction();
            }
        }
        if (!before.equals(DatabaseUtils.stringForQuery(sql,"SELECT sql FROM sqlite_master WHERE name='idx_media_live_modified'",null))
                || !stackIndex.equals(DatabaseUtils.stringForQuery(sql,"SELECT sql FROM sqlite_master WHERE name='idx_media_stack'",null))
                || DatabaseUtils.queryNumEntries(sql,"media","stack_id>0")!=count/2)
            throw new AssertionError("Failed to restore synthetic state");
        tags(false);
        tags(true);
        combined();
        new TagSetTrial(db,count,out).run();
    }

    /** Compare the pre-2.0.137 plan to the production planner under the same page-cache conditions. */
    void compareCoverRead() {
        var q=new LibraryQuery();
        q.sort="modified";
        q.ascending=false;
        q.foldStacks=true;
        var scope=q.indexScope(db,false);
        if(!scope.args.isEmpty())throw new AssertionError("Use unfiltered synthetic media");
        var source=q.indexBrowse(scope,true);
        String cols="m.id,m.date_modified,m.stack_id,cards.visible_count";
        String singles="SELECT m.id,m.date_modified,0,1 FROM media m WHERE ("+scope.where+")"
                +" AND m.id NOT IN(SELECT id FROM media WHERE stack_id>0)";
        var group=new SmartRule.Sql("("+scope.where+") AND m.stack_id>0",scope.args);
        String prior=q.browse(group,true).select(cols)
                .replace("FROM media m LEFT JOIN media_stacks own","FROM media m INDEXED BY idx_media_stack LEFT JOIN media_stacks own");
        if(!prior.contains("INDEXED BY idx_media_stack") || !prior.contains("CROSS JOIN media m"))
            throw new AssertionError("Review the reference query after planner changes");
        String legacy=singles+" UNION ALL "+prior+" ORDER BY 2 DESC,1 DESC";
        String current=q.orderedIndexSql(scope,source,cols);
        compare("covers","chronological",count*3/5,
                new Plan("rejoin",legacy,true),new Plan("covering",current,true));
    }

    private long allocatedBytes() {
        return (DatabaseUtils.longForQuery(sql,"PRAGMA page_count",null)
                -DatabaseUtils.longForQuery(sql,"PRAGMA freelist_count",null))
                *DatabaseUtils.longForQuery(sql,"PRAGMA page_size",null);
    }

    private void measureUpdates(String label) {
        long[] times=new long[RUNS];
        for(int i=-1;i<RUNS;i++) {
            long start=SystemClock.elapsedRealtimeNanos();
            sql.execSQL("UPDATE media SET stack_id=0 WHERE id%10 BETWEEN 1 AND 5");
            sql.execSQL("UPDATE media SET stack_id=1+(id-1)/10 WHERE id%10 BETWEEN 1 AND 5");
            if (i>=0) times[i]=SystemClock.elapsedRealtimeNanos()-start;
        }
        out.accept("changes group="+label+" rows="+count+" updateUs="+BenchmarkQueries.summary(times));
    }

    private void measureScans(String label) {
        String columns="m.id,m.date_modified,m.stack_id";
        var flat=new LibraryQuery().browse(db);
        String baseline=flat.select(columns)+TAIL;
        String notIn="SELECT "+columns+" FROM media m WHERE "+LIVE+TAIL;
        compare(label,"flat",count,
                new Plan("default",baseline,false),new Plan("forward",baseline,true),
                new Plan("pending",notIn,true));
        var folded=new LibraryQuery();
        folded.foldStacks=true;
        String selected=columns+",cards.visible_count";
        String original=folded.browse(db).select(selected)+TAIL;
        String subset=folded.browse(new SmartRule.Sql(LIVE+" AND m.stack_id>0",List.of()),true).select(selected);
        String split="SELECT "+columns+",1 FROM media m WHERE "+LIVE+" AND m.stack_id<=0 UNION ALL "+subset
                +" ORDER BY 2 DESC,1 DESC";
        var scope=folded.where(db);
        String noMembership=folded.orderedIndexSql(scope,folded.browse(scope,true),selected);
        if ("hidden".equals(label)||"partial".equals(label)) {
            compare(label,"folded",count*3/5,
                    new Plan("split",split,true),new Plan("membership",noMembership,true));
        } else {
            compare(label,"folded",count*3/5,
                    new Plan("default",original,false),new Plan("forward",original,true),
                    new Plan("split",split,true));
        }
    }

    private void combined() {
        int n=0;
        for(int id=10;id<=count;id+=10) if (id%7!=0 && id%6>=4)n++;
        SmartRule tree=new SmartRule();
        for(int tag=1;tag<=3;tag++)tree.conditions.add(new SmartRule.Condition("tagId","eq",""+tag));
        tree.conditions.add(new SmartRule.Condition("rating","gte","4"));
        tree.conditions.add(new SmartRule.Condition("favorite","eq","0"));
        SearchSpec filters=new SearchSpec();filters.advanced=tree.toJson();filters.fold=false;
        var query=filters.query();
        var source=query.browse(db);
        String original="SELECT m.id,m.date_modified FROM media m WHERE "
                +LibraryQuery.visibleMedia("all")+" AND m.hidden=0"+com.animeshelf.app.hidden.HiddenSql.notPending("m")
                +" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?)"
                +" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?)"
                +" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?) AND m.rating>=? AND m.favorite=?"+TAIL;
        String compiled=source.select("m.id,m.date_modified")+TAIL;
        String rowid="SELECT m.id,m.date_modified FROM media m NOT INDEXED WHERE "+source.where()+TAIL;
        String[] bindings=source.args().toArray(new String[0]);
        var plans=new Plan[]{
            new Plan("legacy",original,false,"1","2","3","4","0"),
            new Plan("compound",original.replace(" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?)"
                    +" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?)"
                    +" AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=?)",
                    " AND m.id IN(SELECT media_id FROM media_tags WHERE tag_id=? INTERSECT SELECT media_id FROM media_tags WHERE tag_id=? INTERSECT SELECT media_id FROM media_tags WHERE tag_id=?)"),
                    false,"1","2","3","4","0"),
            new Plan("app",compiled,false,bindings),
            new Plan("point",rowid,false,bindings),
            new Plan("third",original.replace("FROM media m WHERE","FROM media m NOT INDEXED WHERE"),false,"3","2","1","4","0")
        };
        for (var plan:plans) explain("tags","mixed",plan);
        compare("tags","mixed",n,plans);
    }

    private void explain(String series,String scope,Plan plan) {
        StringBuilder result=new StringBuilder();
        try (var rows=sql.rawQuery("EXPLAIN QUERY PLAN "+plan.sql(),plan.args())) {
            while(rows.moveToNext())result.append(rows.getString(3)).append('/');
        }
        out.accept("plan "+series+" "+scope+" "+plan.name()+" "+result);
    }

    private void tags(boolean rare) {
        int third=rare?4:3;
        String prefix="SELECT m.id,m.date_modified FROM media m WHERE "+LIVE+" AND ";
        String group=prefix+"m.id IN(SELECT media_id FROM media_tags WHERE tag_id IN (1,2,"+third
                +") GROUP BY media_id HAVING COUNT(*)=3)"+TAIL;
        String repeated=prefix+"m.id IN(SELECT media_id FROM media_tags WHERE tag_id=1) AND "
                +"m.id IN(SELECT media_id FROM media_tags WHERE tag_id=2) AND "
                +"m.id IN(SELECT media_id FROM media_tags WHERE tag_id="+third+")"+TAIL;
        String intersect=prefix+"m.id IN(SELECT media_id FROM media_tags WHERE tag_id="+third
                +" INTERSECT SELECT media_id FROM media_tags WHERE tag_id=2"
                +" INTERSECT SELECT media_id FROM media_tags WHERE tag_id=1)"+TAIL;
        String probe=prefix.replace("FROM media m WHERE","FROM media m NOT INDEXED WHERE")
                +"m.id IN(SELECT media_id FROM media_tags WHERE tag_id="+third+")"
                +" AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=2)"
                +" AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id=1)"+TAIL;
        var filters=new SearchSpec();
        filters.fold=false;
        for(int t:List.of(1,2,third)) filters.filters.put("tag:"+t,"test");
        var query=filters.query();
        var source=query.browse(db);
        String actual=source.select("m.id,m.date_modified")+TAIL;
        compare("tags",rare?"rare":"dense",count/(rare?1994:10),
                new Plan("group",group,false),new Plan("three",repeated,false),
                new Plan("intersect",intersect,false),new Plan("probe",probe,false),
                new Plan("app",actual,false,source.args().toArray(new String[0])),
                new Plan("point","SELECT m.id,m.date_modified FROM media m NOT INDEXED WHERE "+source.where()+TAIL,
                        false,source.args().toArray(new String[0])));
    }

    // Interleave variants so a warmed page cache and variable clock rate do not favor the same plan.
    private void compare(String series,String scope,int expected,Plan... plans) {
        long[][] full=new long[plans.length][RUNS],prefix=new long[plans.length][RUNS];
        int[] windows=new int[plans.length];
        for (int pass=-1;pass<RUNS;pass++) {
            for (int turn=0;turn<plans.length;turn++) {
                int index=(turn+pass+1)%plans.length;
                Plan plan=plans[index];
                long start=SystemClock.elapsedRealtimeNanos();
                int read=0,loads=0,previous=-1;
                long hash=0xcbf29ce484222325L;
                try (var rows=sql.rawQuery(plan.sql(),plan.args())) {
                    if (!(rows instanceof SQLiteCursor cursor)) throw new AssertionError("Not SQLiteCursor");
                    if (plan.large()) {
                        cursor.setFillWindowForwardOnly(true);
                        cursor.setWindow(new CursorWindow("trial",8L<<20));
                    }
                    if (rows.getCount()!=expected) throw new AssertionError(series+"/"+plan.name()+" count "+rows.getCount()+" expected "+expected);
                    int columns=rows.getColumnCount();
                    while (rows.moveToNext()) {
                        int position=cursor.getWindow().getStartPosition();
                        if (position!=previous) {loads++;previous=position;}
                        for (int col=0;col<columns;col++) hash=(hash^rows.getLong(col))*0x100000001b3L;
                        if (++read==Math.min(72,expected)&&pass>=0)
                            prefix[index][pass]=SystemClock.elapsedRealtimeNanos()-start;
                    }
                }
                long elapsed=SystemClock.elapsedRealtimeNanos()-start;
                String key=series.equals("tags")?series+scope:scope;
                Long reference=digests.putIfAbsent(key,hash);
                if (read!=expected || reference!=null&&reference!=hash)
                    throw new AssertionError("Different rows "+scope+" "+plan.name());
                if (pass>=0) {
                    full[index][pass]=elapsed;
                    windows[index]=loads;
                } else if (series.equals("cover")&&index==1 || series.equals("tags")&&!scope.equals("mixed")&&index==3) {
                    explain(series,scope,plan);
                }
            }
        }
        for (int i=0;i<plans.length;i++) out.accept("trial group="+series+" scope="+scope+
                " plan="+plans[i].name()+" windowCount="+windows[i]+" prefixUs="+BenchmarkQueries.summary(prefix[i])+
                " fullUs="+BenchmarkQueries.summary(full[i]));
    }
}
