package com.animeshelf.app;

import android.os.SystemClock;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** Run the production search compiler and gallery page loader on the same synthetic library. */
final class BenchmarkQueries {
    private static final int PAGE=72, RUNS=5;
    private final AppDatabase library;
    private final int count;
    private final Consumer<String> output;
    private BenchmarkQueries(AppDatabase library,int count,Consumer<String> output) {
        this.library=library;this.count=count;this.output=output;
    }
    static void run(AppDatabase db,int count,Consumer<String> output) {
        var suite=new BenchmarkQueries(db,count,output);
        suite.measure("plain",new LibraryQuery(),count);
        suite.measure("dense",suite.rules(1),count);
        suite.measure("rare",suite.rules(4),count/997);
        int expected=0;
        for (int id=10;id<=count;id+=10) if (id%7!=0 && id%6>=4) expected++;
        suite.measure("combined",suite.rules(1,2,3),expected);
        var folded=new LibraryQuery();
        folded.foldStacks=true;
        suite.measure("folded",folded,count*3/5);
        suite.compareReader(folded,count*3/5);
        var denseFolded=suite.rules(1);
        denseFolded.foldStacks=true;
        suite.measure("denseFolded",denseFolded,count*3/5);
    }

    private LibraryQuery rules(int... tags) {
        SmartRule tree=new SmartRule();
        for (int id:tags) tree.conditions.add(new SmartRule.Condition("tagId","eq",""+id));
        if (tags.length>1) {
            tree.conditions.add(new SmartRule.Condition("rating","gte","4"));
            tree.conditions.add(new SmartRule.Condition("favorite","eq","0"));
        }
        SearchSpec spec=new SearchSpec();
        spec.advanced=tree.toJson();
        spec.fold=false;
        return spec.query();
    }

    private void measure(String name,LibraryQuery query,int expected) {
        query.sort="modified";
        query.ascending=false;
        query.grouping="none";
        var db=library.getReadableDatabase();
        long[] first=new long[RUNS],page=new long[RUNS],full=new long[RUNS];
        long[] grid=new long[RUNS],preview=new long[RUNS];
        long hash=0;
        for (int pass=-1;pass<RUNS;pass++) {
            long start=SystemClock.elapsedRealtimeNanos();
            var source=query.browse(library);
            String sql=source.select("m.id,m.date_modified")+" ORDER BY "+query.order();
            String[] values=source.args().toArray(new String[0]);
            int read=0;
            long current=0xcbf29ce484222325L;
            long[] prefix=new long[Math.min(PAGE,expected)];
            long firstNanos=0;
            try (var rows=db.rawQuery(sql,values)) {
                if (rows.getCount()!=expected) throw new AssertionError(name+" count="+rows.getCount()+" expected="+expected);
                while (rows.moveToNext()) {
                    long id=rows.getLong(0);
                    if (read<prefix.length) prefix[read]=id;
                    current=(current^id)*0x100000001b3L;
                    if (++read==prefix.length) firstNanos=SystemClock.elapsedRealtimeNanos()-start;
                }
            }
            long elapsed=SystemClock.elapsedRealtimeNanos()-start;
            if (read!=expected || pass>=0 && current!=hash) throw new AssertionError("Result changed "+name);
            hash=current;
            start=SystemClock.elapsedRealtimeNanos();
            List<Models.MediaItem> actual=query.page(library,0,PAGE);
            long pageNanos=SystemClock.elapsedRealtimeNanos()-start;
            if (actual.size()!=prefix.length) throw new AssertionError("Missing first page");
            for (int i=0;i<prefix.length;i++) if (actual.get(i).id!=prefix[i])
                throw new AssertionError(name+" order "+i);
            long gridTime=readGrid(query,expected,current);
            long previewTime=readLead(query,prefix);
            if (pass>=0) {
                grid[pass]=gridTime;
                preview[pass]=previewTime;
                first[pass]=firstNanos;
                full[pass]=elapsed;
                page[pass]=pageNanos;
            }
        }
        output.accept("scale="+count+" query="+name+" matches="+expected+" hash="+Long.toUnsignedString(hash,16)
                +" cursorPrefixUs="+summary(first)+" cursorFullUs="+summary(full)+" hydratedLimitUs="+summary(page)
                +" gridUs="+summary(grid)+" previewIdsUs="+(preview[0]<0?"fallback":summary(preview)));
    }
    private long readGrid(LibraryQuery query,int expected,long hash) {
        long start=SystemClock.elapsedRealtimeNanos();
        SmartRule.Sql scope=query.indexScope(library,false);
        var source=query.indexBrowse(scope,query.folds(library));
        String fields="m.id,m.date_modified"+(source.folded()?",m.stack_id,cards.visible_count"
                :"globalSearch".equals(query.mode)?",m.stack_id":"");
        String sql=query.orderedIndexSql(scope,source,fields);
        long current=0xcbf29ce484222325L;
        try (var scan=IndexWindow.open(library,sql,source.args().toArray(new String[0]),null)) {
            if(scan.rows.getCount()!=expected) throw new AssertionError("Grid count");
            while(scan.rows.moveToNext()) {
                current=(current^scan.rows.getLong(0))*0x100000001b3L;
                if (source.folded() && scan.rows.getInt(3)!=(scan.rows.getLong(2)>0?5:1))
                    throw new AssertionError("Stack member count");
            }
        }
        if (current!=hash) throw new AssertionError("Grid order differs");
        return SystemClock.elapsedRealtimeNanos()-start;
    }

    private void compareReader(LibraryQuery query,int expected) {
        var scope=query.indexScope(library,false);
        var source=query.indexBrowse(scope,true);
        String sql=query.orderedIndexSql(scope,source,"m.id,m.date_modified,m.stack_id,cards.visible_count");
        try (var plan=library.getReadableDatabase().rawQuery("EXPLAIN QUERY PLAN "+sql,source.args().toArray(new String[0]))) {
            while(plan.moveToNext()) output.accept("foldedPlan="+plan.getString(3));
        }
        try (var scan=IndexWindow.open(library,sql,source.args().toArray(new String[0]),null)) {
            var c=scan.rows;
            if(c.getCount()!=expected)throw new AssertionError("Wrong count");
            if(!new CursorRows(c).singleWindow()) {
                output.accept("reader rows="+expected+" refill=true");
                return;
            }
            // Reuse the exact same populated window and alternate which reader goes first.
            long[][] samples=new long[2][RUNS];
            long expectedHash=0;
            for(int pass=-1;pass<RUNS;pass++)for(int turn=0;turn<2;turn++) {
                int mode=(pass+1+turn)%2;
                c.moveToPosition(-1);
                long hash=0;
                long start=System.nanoTime();
                if(mode==0) {
                    while(c.moveToNext()) hash=hash*31+c.getLong(0)+c.getLong(1)
                            +(c.isNull(1)?31:0)+(c.getInt(3)>1?c.getLong(2):0);
                } else {
                    var rows=new CursorRows(c);
                    while(rows.moveToNext())hash=hash*31+rows.getLong(0)+rows.getLong(1)
                            +(rows.isNull(1)?31:0)+(rows.getInt(3)>1?rows.getLong(2):0);
                }
                long ns=System.nanoTime()-start;
                if(pass<0&&turn==0)expectedHash=hash;
                if(hash!=expectedHash)throw new AssertionError("Row mismatch");
                if(pass>=0)samples[mode][pass]=ns;
            }
            output.accept("reader rows="+expected+" hash="+Long.toHexString(expectedHash)
                    +" cursorUs="+summary(samples[0])+" singleUs="+summary(samples[1]));
        }
    }

    private long readLead(LibraryQuery query,long[] prefix) {
        long start=SystemClock.elapsedRealtimeNanos();
        if (!(query.indexScope(library,true) instanceof SearchPrefix trial)) return -1;
        var preview=trial.read(library,query,query.folds(library),PAGE);
        long elapsed=SystemClock.elapsedRealtimeNanos()-start;
        if(preview==null)return -1;
        if(!Arrays.equals(prefix,preview.ids()))throw new AssertionError("Unexpected preview");
        if(query.foldStacks) for(long id:prefix) {
            var card=preview.cards().get(id);
            if (id%10==5 ? card==null || card.count()!=5 || card.stack()!=1+(id-1)/10 : card!=null)
                throw new AssertionError("Preview stack differs");
        }
        return elapsed;
    }

    static String summary(long[] values) {
        Arrays.sort(values);
        return values[RUNS/2]/1000+"["+values[0]/1000+","+values[RUNS-1]/1000+"]";
    }
}
