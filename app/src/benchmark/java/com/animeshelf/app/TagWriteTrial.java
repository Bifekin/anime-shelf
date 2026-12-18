package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Use only through SyntheticLibrary. The temporary index profiles are rolled back unconditionally. */
final class TagWriteTrial {
    private static final int RUNS=5;
    private final AppDatabase library;
    private final SQLiteDatabase db;
    private final int count;
    private final Consumer<String> out;

    TagWriteTrial(AppDatabase library,int count,Consumer<String> out) {
        this.library=library;
        this.db=library.getWritableDatabase();
        this.count=count;
        this.out=out;
    }

    void run() throws Exception {
        int width=Math.min(count,5000);
        long before=pragma("page_count");
        long old=number("SELECT count(*) FROM sqlite_master WHERE type='index' AND name IN"
                +"('idx_media_tags_tag','idx_media_tags_media')");
        long[] expected=new long[4];
        long expectedOrder=0xcbf29ce484222325L;
        for (int id=count;id>0;id-=10)
            if (id%7!=0 && id%6>=4) expectedOrder=(expectedOrder^id)*0x100000001b3L;
        LibraryQuery combined=BenchmarkQueries.rules(1,2,3);
        combined.sort="modified";
        combined.ascending=false;
        combined.grouping="none";
        List<Long> ids=new ArrayList<>(width);
        for(long i=1;i<=width;i++)ids.add(i);
        long jobs=number("SELECT count(*) FROM sidecar_jobs");
        // Symmetrical order to expose cache and scheduling effects. Profiles use the same database.
        String[] profiles={"both","media","tag","compound","compound","tag","media","both"};
        for(int pass=0;pass<profiles.length;pass++) {
            String profile=profiles[pass];
            db.beginTransactionNonExclusive();
            try {
                if (profile.equals("both") || profile.equals("tag"))
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_tags_tag ON media_tags(tag_id)");
                else db.execSQL("DROP INDEX IF EXISTS idx_media_tags_tag");
                if (profile.equals("both") || profile.equals("media"))
                    db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_tags_media ON media_tags(media_id)");
                else db.execSQL("DROP INDEX IF EXISTS idx_media_tags_media");
                long bytes=(pragma("page_count")-pragma("freelist_count"))*pragma("page_size");
                db.execSQL("INSERT INTO tags(id,name) VALUES(5000,'临时样本标签')");
                long[][] durations=new long[9][RUNS];
                String[] reads={
                    "SELECT count(*) FROM media_tags WHERE tag_id=1",
                    "SELECT sum(media_id) FROM media_tags WHERE tag_id=2",
                    "SELECT sum(tag_id) FROM media_tags WHERE media_id IN (SELECT id FROM media WHERE id<="+width+")",
                    "SELECT count(*) FROM media_tags a WHERE a.tag_id=2 AND EXISTS"
                        +"(SELECT 1 FROM media_tags b WHERE b.media_id=a.media_id AND b.tag_id=3)"
                };
                for (int step=-1;step<RUNS;step++){
                    for(int i=0;i<reads.length;i++){
                        long mark=clock();
                        long n=number(reads[i]);
                        if(step>=0)durations[i][step]=clock()-mark;
                        if(pass==0 && step<0)expected[i]=n;
                        if(n<=0 || n!=expected[i])throw new AssertionError("Read differs "+i);
                    }
                    long search=clock();
                    SmartRule.Sql scope=combined.indexScope(library,false);
                    var source=combined.indexBrowse(scope,combined.folds(library));
                    String sql=combined.orderedIndexSql(scope,source,"m.id,m.date_modified,m.stack_id");
                    long hash=0xcbf29ce484222325L;
                    try (var scan=IndexWindow.open(library,sql,source.args().toArray(new String[0]),null)) {
                        while (scan.rows.moveToNext()) hash=(hash^scan.rows.getLong(0))*0x100000001b3L;
                    }
                    if (step>=0) durations[8][step]=clock()-search;
                    if (hash!=expectedOrder) throw new AssertionError("Search order differs");
                    db.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
                    long mark=clock();
                    db.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,5000 FROM media WHERE id<="+width);
                    if(step>=0)durations[4][step]=clock()-mark;
                    if(number("SELECT count(*) FROM media_tags WHERE tag_id=5000")!=width)
                        throw new AssertionError("Wrong number added");
                    mark=clock();
                    db.execSQL("DELETE FROM media_tags WHERE tag_id=5000");
                    if(step>=0)durations[5][step]=clock()-mark;
                    if(number("SELECT count(*) FROM media WHERE id<="+width+" AND tag_count<>30")!=0)
                        throw new AssertionError("Tag counts changed");
                    db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                    mark=clock();
                    int added=BulkMetadataEdit.tags(library,ids,List.of(5000L),List.of(),null);
                    if(step>=0)durations[6][step]=clock()-mark;
                    if(added!=width || number("SELECT count(*) FROM media_tags WHERE tag_id=5000")!=width)
                        throw new AssertionError("Wrong bulk add");
                    mark=clock();
                    int removed=BulkMetadataEdit.tags(library,ids,List.of(),List.of(5000L),null);
                    if(step>=0)durations[7][step]=clock()-mark;
                    if(removed!=width || number("SELECT count(*) FROM media_tags WHERE tag_id=5000")!=0
                            || number("SELECT count(*) FROM media WHERE id<="+width+" AND tag_count<>30")!=0
                            || number("SELECT count(*) FROM sidecar_jobs WHERE status='PENDING' AND media_id<="+width)!=width)
                        throw new AssertionError("Wrong bulk removal or pending metadata");
                }
                String[] labels={"count","ids","byMedia","combined","add","remove","bulkAdd","bulkRemove","appGrid"};
                StringBuilder line=new StringBuilder("tagWrite pass="+pass+" plan="+profile+" n="+width+" bytes="+bytes);
                for(int i=0;i<labels.length;i++) line.append(" ").append(labels[i]).append("Us=").append(BenchmarkQueries.summary(durations[i]));
                out.accept(line.toString());
            } finally {
                db.endTransaction();
            }
            if(pragma("page_count")!=before || number("SELECT count(*) FROM tags WHERE id=5000")!=0
                    || number("SELECT count(*) FROM sidecar_jobs")!=jobs ||
                    number("SELECT count(*) FROM sqlite_master WHERE type='index' AND name IN"
                            +"('idx_media_tags_tag','idx_media_tags_media')")!=old ||
                    number("SELECT count(*) FROM media_tags")!=30L*count)
                throw new AssertionError("Unexpected state after rollback");
        }
    }

    private long pragma(String field){ return number("PRAGMA "+field); }
    private static long clock(){ return SystemClock.elapsedRealtimeNanos(); }
    private long number(String sql){ return DatabaseUtils.longForQuery(db,sql,null); }
}
