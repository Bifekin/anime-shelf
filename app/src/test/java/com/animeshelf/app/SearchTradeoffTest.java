package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import java.util.function.LongSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Compare plans on the real schema. Milliseconds are evidence, not CI time limits. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
public class SearchTradeoffTest {
    private SQLiteDatabase sql;
    private AppDatabase db;

    @Before public void open()throws Exception{
        Assume.assumeTrue(Boolean.getBoolean("search.tradeoffs")
                ||"1".equals(System.getenv("ANIMESHELF_SEARCH_TRADEOFFS")));
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());sql=db.getWritableDatabase();
    }
    private void seed(int count){
        sql.beginTransaction();
        try{
            sql.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<"+count+")"
                    +" INSERT INTO media(id,name,uri,size,width,height,date_modified,sort_name,relative_path,folder_key,volume)"
                    +" SELECT i,(120000000+i)||'_p'||(i%10)||'.jpg','content://scale/'||i,500+i,30,40,1700000000000+i,"
                    +" printf('%09d',i),'A/','A','primary' FROM n");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        System.out.println("sqlite="+DatabaseUtils.stringForQuery(sql,"SELECT sqlite_version()",null)+" rows="+count+" fts="+GlobalSearch.hasFts5(sql));
    }
    private long value(String statement,String...params){return DatabaseUtils.longForQuery(sql,statement,params);}
    private void explain(String statement,String...params){
        StringJoiner log=new StringJoiner(" | ");
        try(var c=sql.rawQuery("EXPLAIN QUERY PLAN "+statement,params)){
            while(c.moveToNext())log.add(c.getString(3));
        }
        System.out.println(log);
    }
    private static double time(LongSupplier f,long expected){
        long start=System.nanoTime();long result=f.getAsLong();long elapsed=System.nanoTime()-start;
        assertEquals(expected,result);
        return elapsed/1e6;
    }
    private static String stats(double[] samples){
        Arrays.sort(samples);
        return String.format(Locale.ROOT,"%.4f [%.4f..%.4f]",samples[samples.length/2],samples[0],samples[samples.length-1]);
    }
    private static void pair(String label,LongSupplier base,LongSupplier next,long expected){
        double coldA=time(base,expected),coldB=time(next,expected);
        double[] a=new double[7],b=new double[7];
        for(int i=0;i<a.length;i++){
            boolean first=(i&1)==0;
            if(first)a[i]=time(base,expected);
            b[i]=time(next,expected);
            if(!first)a[i]=time(base,expected);
        }
        System.out.println(label+" first="+coldA+"/"+coldB+" baseline="+stats(a)+" trial="+stats(b));
    }
    @Test public void tagsAndWorkNumber(){
        seed(50000);
        sql.beginTransaction();
        try{
            sql.execSQL("INSERT INTO tags(id,name) SELECT id,'tag-'||id FROM media WHERE id<=3000");
            for(int i=0;i<3;i++)sql.execSQL("INSERT INTO media_tags(media_id,tag_id)"
                    +" SELECT id,1+(id%1000)+"+(i*1000)+" FROM media");
            sql.execSQL("INSERT INTO tag_groups(id,name) VALUES(1,'small'),(2,'dense')");
            sql.execSQL("INSERT INTO tag_group_items VALUES(1,1),(1,2),(1,1001)");
            sql.execSQL("INSERT INTO tag_group_items SELECT 2,id FROM tags WHERE id<=2034");
            sql.execSQL("UPDATE media SET hidden=1 WHERE id=1001");
            sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,1,0,0)");
            sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(1,1,1),(1000,1,2)");
            LibrarySchema.bumpLibraryRevision(sql);LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        for(int id=1;id<=2;id++){
            LibraryQuery q=new LibraryQuery();q.mode="tagGroup";q.id=id;
            var scope=q.where(db);
            String old=scope.where;
            int from=old.indexOf("EXISTS(SELECT 1 FROM media_tags mt JOIN tag_group_items");
            assertTrue(from>=0);
            String relation=old.substring(from,old.indexOf("gi.group_id=?)",from)+"gi.group_id=?)".length());
            String revised=old.replace(relation,"m.id IN(SELECT mt.media_id FROM tag_group_items gi CROSS JOIN media_tags mt"
                    +" ON mt.tag_id=gi.tag_id WHERE gi.group_id=?)");
            var args=scope.args.toArray(new String[0]);
            String base="SELECT count(*) FROM media m WHERE "+old;
            String next="SELECT count(*) FROM media m NOT INDEXED WHERE "+revised;
            explain(base,args);explain(next,args);
            int expected=id==1?99:49999;
            pair("tag-count-"+id,()->value(base,args),()->value(next,args),expected);
            q.foldStacks=false;assertEquals(expected,q.count(db));
            assertEquals(id==1,TagQueryPlan.smallGroup(sql,id));
            pair("app-count-"+id,()->value(base,args),()->q.count(db),expected);
            var original=q.page(db,0,240).stream().map(m->m.id).toList();
            assertEquals(Math.min(expected,240),original.size());
            assertEquals(original,q.ids(db).subList(0,original.size()));
            q.foldStacks=true;assertEquals(expected-1,q.count(db));
            assertEquals(expected-1,q.ids(db).size());
        }
        String path="SELECT count(*) FROM media m WHERE m.name LIKE ? ESCAPE '\\'";
        String trial="SELECT count(*) FROM media m NOT INDEXED WHERE m.id IN(SELECT rowid FROM media_fts"
                +" WHERE name MATCH ?) AND m.name LIKE ? ESCAPE '\\'";
        if(GlobalSearch.hasFts5(sql))for(String term:List.of("120000123_p3","_p0.jpg")){
            String pattern=GlobalSearch.pattern(term);
            String key=term.startsWith("_")?"\"_p0.jpg\"":"\"120000123\"";
            pair(term,()->value(path,pattern),()->value(trial,key,pattern),term.startsWith("_")?5000:1);
        }
    }

    // Reproduce the original per-request cursor over this fully granted collection.
    // Do not use this baseline to load real media or to omit any grant checks.
    private long originalBookmarkCount(){
        var guard=new IntegrityLibraryAccess(db.appContext());
        var page=new LinkedHashMap<Long,String>();
        var allowed=new HashMap<Long,Long>();
        var signal=new android.os.CancellationSignal();
        int count=0;long newest=0;String cover=null;
        String filter=LibraryQuery.visibleMedia("all")+" AND m.is_video=0"
                +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m");
        try(var c=sql.rawQuery("SELECT m.id,m.uri,b.id FROM picture_bookmarks b CROSS JOIN media m"
                +" ON m.id=b.media_id WHERE "+filter+" ORDER BY b.added_at DESC,b.id DESC",null,signal)){
            while(c.moveToNext()){
                long id=c.getLong(0);String uri=c.getString(1);page.put(id,uri);
                if(guard.accept(id,uri,false))allowed.put(id,c.getLong(2));
                if(page.size()<240&&!c.isLast())continue;
                guard.filter(allowed,signal);
                for(var row:page.entrySet()){
                    Long stamp=allowed.get(row.getKey());
                    if(stamp==null)throw new AssertionError("invalid benchmark fixture");
                    newest=Math.max(newest,stamp);
                    if(count++==0)cover=row.getValue();
                }
                page.clear();allowed.clear();
            }
        }
        assertNotNull(cover);assertTrue(newest>0);return count;
    }

    @Test public void bookmarkWindowsOnLargeLibrary()throws Exception{
        seed(50000);
        var app=org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication());
        app.grantPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);
        try{
            sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/'||id");
            var q=PictureBookmarks.query();
            int previous=0;
            for(int count:new int[]{15,2000,50000}){
                var selected=java.util.stream.LongStream.rangeClosed(1,count).boxed().toList();
                var scope=PictureBookmarks.scope(db.appContext());
                long start=System.nanoTime();
                var result=PictureBookmarks.apply(db,scope,selected,null,true);
                double write=(System.nanoTime()-start)/1e6;
                assertEquals(count-previous,result.changed());assertEquals(previous,result.existing());
                assertEquals(0,result.skipped());previous=count;
                int offset=count>240?240:0;
                int rounds=count>2000?3:7;
                double[] card=new double[rounds],page=new double[rounds];
                double[] oldCard=new double[rounds],oldPage=new double[rounds];
                String baseline="SELECT m.* FROM media m WHERE ("+q.where().where+") ORDER BY "+q.order()+" LIMIT ? OFFSET ?";
                String[] paging={"240",Integer.toString(offset)};
                var source=q.browse(db);
                if(count>2000)explain(q.orderedRows(source,q.mediaColumns())+" LIMIT ? OFFSET ?",paging);
                for(int i=0;i<rounds;i++){
                    boolean originalFirst=(i&1)==0;
                    for(int pair=0;pair<2;pair++){
                        if((pair==0)==originalFirst){
                            oldCard[i]=time(this::originalBookmarkCount,count);
                            oldPage[i]=time(()->{
                                assertEquals(count,originalBookmarkCount());
                                return db.rawMedia(baseline,paging).get(0).id;
                            },count-offset);
                        }else{
                            card[i]=time(()->PictureBookmarks.card(db).count(),count);
                            page[i]=time(()->q.page(db,offset,240).get(0).id,count-offset);
                        }
                    }
                }
                assertEquals(db.rawMedia(baseline,paging).stream().map(i->i.id).toList(),
                        q.page(db,offset,240).stream().map(i->i.id).toList());
                System.out.println("bookmarks="+count+" write="+write+" oldSummary="+stats(oldCard)
                        +" summary="+stats(card)+" oldPage="+stats(oldPage)+" page="+stats(page));
            }
        }finally{app.denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES);}
    }

    private void insertFeatures(int from,int to){
        sql.execSQL("INSERT INTO image_search_features(media_id,version,uri,bytes,modified,width,height,digest,summary,dino_global,sscd,dino,local)"
                +" SELECT id,"+ImageSearchIndex.VERSION+",uri,size,date_modified,width,height,lower(hex(randomblob(32))),"
                +"zeroblob(176),zeroblob(384),zeroblob(512),zeroblob(2304),zeroblob(160) FROM media WHERE id BETWEEN "+from+" AND "+to);
    }
    private long usedBytes(){
        return (value("PRAGMA page_count")-value("PRAGMA freelist_count"))*value("PRAGMA page_size");
    }
    @Test public void digestIndexTradeoff()throws Exception{
        seed(51000);insertFeatures(1,50000);
        var index=new ImageSearchIndex(db);
        String missing="a".repeat(64);
        String lookup="SELECT e.digest FROM image_search_features e WHERE e.version=1 AND e.digest=?"
                +" AND e.summary IS NOT NULL AND length(e.dino_global)=384 AND length(e.sscd)=512 LIMIT 1";
        String last=DatabaseUtils.stringForQuery(sql,"SELECT digest FROM image_search_features WHERE media_id=50000",null);
        long base=usedBytes();
        for(String key:new String[]{"baseline","full","prefix"}){
            long start=System.nanoTime();
            if(!key.equals("baseline"))
                sql.execSQL("CREATE INDEX trial_digest ON image_search_features("+(key.equals("full")?"digest":"substr(digest,1,16)")+")");
            double prepare=(System.nanoTime()-start)/1e6;
            long size=usedBytes()-base;
            String read=key.equals("prefix")?lookup.replace("WHERE ","WHERE substr(digest,1,16)=substr(?1,1,16) AND ").replace("e.digest=?","e.digest=?1"):lookup;
            explain(read,missing);
            LongSupplier miss=()->{
                try(var c=sql.rawQuery(read,new String[]{missing})){return c.moveToNext()?1:0;}
            };
            assertEquals(last,DatabaseUtils.stringForQuery(sql,read,new String[]{last}));
            assertNotNull(index.byDigest(last));
            double[] reads=new double[7],writes=new double[5];
            double cold=time(miss,0);
            for(int i=0;i<reads.length;i++)reads[i]=time(miss,0);
            for(int i=0;i<writes.length;i++){
                sql.beginTransaction();
                try{
                    long begin=System.nanoTime();insertFeatures(50001,51000);
                    writes[i]=(System.nanoTime()-begin)/1e6;
                    assertEquals(51000,value("SELECT count(*) FROM image_search_features"));
                }finally{sql.endTransaction();} // rollback identical range for each trial
            }
            System.out.println(key+" build="+prepare+" bytes="+size+" first="+cold+" miss="+stats(reads)+" write1000="+stats(writes));
            if(!key.equals("baseline"))sql.execSQL("DROP INDEX trial_digest");
        }
        long started=System.nanoTime();
        index.prepareDigestHints(()->false);
        double prep=(System.nanoTime()-started)/1e6;
        var plain=new ImageSearchIndex(db);
        String[] misses=new String[32];
        var random=new Random(337);
        for(int i=0;i<misses.length;i++)misses[i]=String.format(Locale.ROOT,"%016x",random.nextLong())+"e".repeat(48);
        double[] normal=new double[misses.length],filtered=new double[misses.length];
        for(int i=0;i<misses.length;i++){
            String d=misses[i];
            if((i&1)==0)normal[i]=time(()->plain.byDigest(d)==null?0:1,0);
            filtered[i]=time(()->index.byDigest(d)==null?0:1,0);
            if((i&1)!=0)normal[i]=time(()->plain.byDigest(d)==null?0:1,0);
        }
        System.out.println("hints prep="+prep+" baseline32="+Arrays.stream(normal).sum()+" filtered32="+Arrays.stream(filtered).sum()
                +" normal="+stats(normal)+" filtered="+stats(filtered)+" bytes="+(usedBytes()-base));
        assertNull(index.byDigest(missing));
        assertEquals(last,index.byDigest(last).digest());
        assertNull(index.byDigest(last.substring(0,10)+"f".repeat(54))); // colliding hint
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=50000");
        assertNull(index.byDigest(last));
        sql.execSQL("UPDATE media SET hidden=0 WHERE id=50000");
        sql.execSQL("UPDATE image_search_features SET version=99 WHERE media_id=50000");
        assertNull(index.byDigest(last));
    }
}
