package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.*;

import static org.junit.Assert.*;

/** Host measurements only. Synthetic URIs exercise the authorization path, not provider decode. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ShuffleScaleTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SQLiteDatabase sql;
    private static final String STORE="content://media/external_primary/images/media/";

    @Before public void open() throws Exception {
        f.setup();
        ShuffleMemoryTest.clear(f.db);
        sql=f.db.getWritableDatabase();
        Shadows.shadowOf((Application)f.context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
    }

    @After public void close() {
        Shadows.shadowOf((Application)f.context).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        ShuffleMemoryTest.drain();
        f.close();
    }

    private void seed(int from,int end,int stacks,int size) {
        sql.beginTransactionNonExclusive();
        try {
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE n(x) AS (VALUES("+from+") UNION ALL SELECT x+1 FROM n WHERE x<"+end+")"
                    +" INSERT INTO media(id,uri,name,volume,relative_path,stack_id,favorite)"
                    +" SELECT x,?||x,x||'.jpg','primary','Test/',"
                    +" CASE WHEN x<="+(stacks*size)+" THEN ((x-1)/"+size+")+1 ELSE 0 END,"
                    +" CASE WHEN x IN (2,40000) THEN 1 ELSE 0 END FROM n",new Object[]{STORE});
            if(stacks>0) {
                sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT stack_id,MIN(id),1,1 FROM media WHERE stack_id>0 GROUP BY stack_id");
                sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,stack_id,id FROM media WHERE stack_id>0");
            }
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            LibrarySchema.bumpLibraryRevision(sql);
            LibrarySchema.bumpStackRevision(sql);
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
    }

    @Test public void pickerReadsOnlyNamesAndHierarchy() throws Exception {
        seed(1,50_000,0,0);
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<100)"
                    +" INSERT INTO albums(id,name) SELECT x,printf('A%03d',x) FROM n");
            for(int i=0;i<2;i++)sql.execSQL("INSERT INTO album_items(album_id,media_id,position,added_at)"
                    +" SELECT 1+id%50+?,id,id,1 FROM media",new Object[]{50*i});
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        assertEquals(100000,f.scalar("SELECT COUNT(*) FROM album_items"));
        java.util.function.Supplier<List<Long>> old=()->{
            List<Long> result=new ArrayList<>();
            for(var a:Models.flattenAlbums(f.db.getAlbumDefinitions(false)))if(!a.smart)result.add(a.id);
            return result;
        };
        java.util.function.Supplier<List<Long>> next=()->{
            List<Long> result=new ArrayList<>();
            for(var a:SmartAlbumReferences.choices(f.db,true,0,true))result.add(a.id);
            return result;
        };
        assertEquals(100,next.get().size());
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM album_stats_cache"));
        TaskQueriesScaleTest.compare("PERF02.stale",()->{
            sql.execSQL("DELETE FROM album_stats_cache");
            return old.get();
        },next);
        TaskQueriesScaleTest.compare("PERF02.warm",old,next);
        long x=f.db.createAlbum("同名",1L,false,null),y=f.db.createAlbum("同名",2L,false,null);
        var paths=new HashMap<Long,String>();
        for(var a:SmartAlbumReferences.choices(f.db,true,0,true))paths.put(a.id,a.name);
        assertEquals("A001 / 同名",paths.get(x));assertEquals("A002 / 同名",paths.get(y));
    }

    @Test public void thirtyChangesPersistTheExactSurvivorsAndCursorWithoutThirtyRebuilds()throws Exception{
        seed(1,50_000,0,0);
        var signal=new CancellationSignal();
        var opts=new ShuffleSession.Options(false,1,false);
        for(int pass=0;pass<8;pass++){
            boolean local=((pass/2+pass)&1)==1;
            ShuffleMemoryTest.clear(f.db);
            sql.execSQL("UPDATE media SET rating=0 WHERE rating>0");
            var source=new ShuffleSource(f.context,new LibraryQuery());
            var rows=source.read(false,1,signal);
            assertEquals(50000,rows.ids().length);
            var order=new ShuffleOrder(rows.ids(),rows.stacks(),false,new Random(42),new long[0],new long[0],signal::throwIfCanceled);
            order.indexPositions(signal::throwIfCanceled);
            var root=order;
            var initial=order.ids().clone();
            var store=new ShuffleSettings.Store(f.db,source,true);
            var round=new ShuffleSession.Round(source,order,opts);
            store.save(round);
            ShuffleMemoryTest.drain();
            long firstHead=frame();
            System.gc();
            var sampler=new Sampler();
            long start=System.nanoTime(),heapBefore=heap();
            sampler.start();
            int wholeRows=0;
            try{
                for(int step=0;step<30;step++){
                    long id=order.ids()[0];
                    f.db.setRating(id,4);
                    if(local){
                        var page=ShuffleViewer.resolve(source,order,1,0,opts,ShuffleEdit.NONE,
                                ShuffleEdit.NONE.rating(id,0,4),signal);
                        order=page.order();
                        assertSame(root,order.base());
                        assertEquals(0,page.at());
                        assertEquals(initial[step+1],page.id());
                    }else{
                        var live=source.read(false,1,signal);
                        wholeRows+=live.ids().length;
                        order=order.reconcile(live.ids(),live.stacks(),1,signal::throwIfCanceled);
                        order.indexPositions(signal::throwIfCanceled);
                    }
                    assertEquals(initial[step+1],order.ids()[order.focus()]);
                    assertEquals(-1,order.position(id));
                    round=new ShuffleSession.Round(source,order,opts);
                    long anchor=order.gridId(0);
                    store.remember(round,ShuffleRoundStore.Position.TOP.view(order,0,anchor,false),0,anchor);
                    ShuffleMemoryTest.drain();
                }
            }finally{sampler.interrupt();sampler.join(5000);}
            long elapsed=(System.nanoTime()-start)/1000;
            System.out.println("PERF06 trial="+(pass/2)+" local="+local+" us="+elapsed+" fullRows="+wholeRows
                    +" heapBeforeKiB="+heapBefore+" peakKiB="+sampler.peak);
            assertEquals(local?0:1_499_535,wholeRows);
            assertEquals(local,firstHead==frame());
            assertArrayEquals(Arrays.copyOfRange(initial,30,50000),order.ids());
            // Reopening must not let even a newly re-eligible old entry back into this round.
            f.db.setRating(initial[13],0);
            var reader=new ShuffleSource(f.context,new LibraryQuery());
            var restored=new ShuffleSettings.Store(f.db,reader,true).restore(
                    new ShuffleSession.Round(reader,null,ShuffleSettings.defaults(reader).options()),signal);
            assertArrayEquals(order.ids(),restored.round().order().ids());
            assertEquals(49970,restored.round().size());
            assertEquals(initial[30],restored.anchor().member());
        }
    }
    private long frame(){
        try(var cache=SQLiteDatabase.openDatabase(ShuffleRoundStore.path(f.context).getAbsolutePath(),
                null,SQLiteDatabase.OPEN_READONLY)){
            return android.database.DatabaseUtils.longForQuery(cache,"SELECT MAX(id) FROM draws",null);
        }
    }

    private static long heap() {
        Runtime rt=Runtime.getRuntime();
        return (rt.totalMemory()-rt.freeMemory())/1024;
    }

    private static final class Sampler extends Thread {
        volatile long peak=heap();
        @Override public void run() {
            try {
                while(!isInterrupted()) {
                    peak=Math.max(peak,heap());
                    Thread.sleep(8);
                }
            } catch(InterruptedException done) { /* sampler stopped */ }
        }
    }

    private void measure(String name,int physical,int count,boolean favorites,boolean independent,
                         boolean checkWindow) throws Exception {
        int baseline=f.scalar("SELECT total_changes()");
        var signal=new CancellationSignal();
        // Same candidate reader, same seed, alternating order. Trial zero warms both paths.
        for(int pass=0;pass<12;pass++) {
            int trial=pass/2;
            boolean withGrid=((pass+trial)&1)!=0;
            System.gc();
            var source=new ShuffleSource(f.context,new LibraryQuery());
            var sampler=new Sampler();
            long initial=sampler.peak;
            sampler.start();
            try {
                long t0=System.nanoTime();
                var rows=source.read(favorites,0,signal);
                long t1=System.nanoTime();
                assertEquals(physical,rows.ids().length);
                for(int i=1;i<physical;i++) if(rows.ids()[i]<=rows.ids()[i-1]) fail("non-monotonic id");
                var order=new ShuffleOrder(rows.ids(),rows.stacks(),independent,new Random(123+trial),
                        new long[0],new long[0],signal::throwIfCanceled);
                long indexed=System.nanoTime();
                if(withGrid)order.indexPositions(signal::throwIfCanceled);
                long t2=System.nanoTime();
                assertEquals(count,order.size());
                if(withGrid&&count>0)assertEquals(count-1,order.position(order.gridId(count-1)));
                if(checkWindow) {
                    long[] ids;
                    if(count==1) {
                        assertEquals(physical,order.memberCount(0));
                        int n=Math.min(21,physical);
                        ids=new long[n];
                        for(int i=0;i<n;i++) ids[i]=order.member(0,physical-n+i);
                    } else ids=Arrays.copyOf(order.ids(),Math.min(count,5));
                    var checked=source.verify(ids,favorites,0,ShuffleEdit.NONE,signal);
                    assertEquals(ids.length,checked.size());
                    for(long id:ids) assertTrue(checked.containsKey(id));
                }
                long t3=System.nanoTime();
                long firstUs=0,seekUs=0;
                if(withGrid&&checkWindow){
                    var round=new ShuffleSession.Round(source,order,new ShuffleSession.Options(favorites,0,independent));
                    var expansion=count==1 && physical>480?
                            new ShuffleGridWindow.Expansion(order.stack(0),order.gridId(0),true):ShuffleGridWindow.Expansion.NONE;
                    long begin=System.nanoTime();
                    var first=ShuffleGridWindow.read(round,expansion,ShuffleGridWindow.Anchor.TOP,4,64,null,java.util.Set.of(),signal);
                    firstUs=(System.nanoTime()-begin)/1000;
                    int at=first.layout.size*9/10;
                    var target=new ShuffleGridWindow.Anchor(first.layout.id(at),at,0);
                    begin=System.nanoTime();
                    var jumped=ShuffleGridWindow.read(round,expansion,target,4,64,null,java.util.Set.of(),signal);
                    seekUs=(System.nanoTime()-begin)/1000;
                    assertEquals(target.member(),jumped.rows.get(jumped.local(at)).id);
                    assertTrue(first.rows.size()<=67&&jumped.rows.size()<=67);
                    assertSame(order,jumped.round.order());
                }
                long peak=Math.max(heap(),sampler.peak);
                // Report retention separately from transient allocation and Android's native cursor memory.
                System.gc();
                long steady=heap();
                assertEquals(count,order.size());
                assertTrue(source.current());
                System.out.println((withGrid?"SHUFFLE sample=":"LEGACY sample=")+name+" trial="+trial+" rows="+physical+" positions="+count
                        +" firstUs="+firstUs+" seekUs="+seekUs
                        +" readMs="+(t1-t0)/1_000_000+" shuffleMs="+(indexed-t1)/1_000_000
                        +" indexUs="+(t2-indexed)/1000
                        +" readyMs="+(t2-t0)/1_000_000+" verifyUs="+(t3-t2)/1000
                        +" javaStartKiB="+initial+" javaPeakKiB="+peak+" retainedDeltaKiB="+(steady-initial));
                if(withGrid)saveAndResume(name,trial,
                        new ShuffleSession.Round(source,order,new ShuffleSession.Options(favorites,0,independent)),
                        signal,checkWindow);
            } finally {
                sampler.interrupt();
                sampler.join();
            }
        }
        assertEquals(baseline,f.scalar("SELECT total_changes()"));
        assertEquals(0,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
    }

    private void saveAndResume(String name,int trial,ShuffleSession.Round round,CancellationSignal signal,
                               boolean checkWindow){
        var source=round.source();
        var order=round.order();
        int at=Math.min(order.size()-1,2400);
        var anchor=new ShuffleGridWindow.Anchor(order.gridId(at),at,-37);
        var position=new ShuffleRoundStore.Position(anchor,ShuffleGridWindow.Expansion.NONE,ShuffleGridWindow.Anchor.TOP);
        var store=new ShuffleSettings.Store(f.db,source,true);
        long start=System.nanoTime();
        store.remember(round,position,-1,0);
        ShuffleMemoryTest.drain();
        long written=System.nanoTime();
        var reader=new ShuffleSource(f.context,new LibraryQuery());
        var next=new ShuffleSettings.Store(f.db,reader,true);
        var base=new ShuffleSession.Round(reader,null,ShuffleSettings.defaults(reader).options());
        var resume=next.restore(base,signal);
        long cold=System.nanoTime();
        var restored=resume.round().order();
        assertNotNull(restored);
        assertEquals(round.options(),resume.round().options());
        assertEquals(anchor,resume.anchor());
        assertArrayEquals(order.ids(),restored.ids());
        assertEquals(order.memberTotal(),restored.memberTotal());
        for(int i=0;i<order.size();i++){
            if(order.gridId(i)!=restored.gridId(i)||order.stack(i)!=restored.stack(i)
                    ||order.memberCount(i)!=restored.memberCount(i))fail("changed card "+i);
        }
        long begin=System.nanoTime();
        if(checkWindow){
            var page=ShuffleGridWindow.read(resume.round(),resume.expansion(),anchor,4,64,null,Set.of(),signal);
            assertSame(restored,page.round.order());
            assertEquals(anchor.member(),page.rows.get(page.local(at)).id);
        }
        long hotUs=(System.nanoTime()-begin)/1000;
        System.out.println("SHUFFLE memory="+name+" trial="+trial+" rows="+order.memberTotal()
                +" writeUs="+(written-start)/1000+" coldUs="+(cold-written)/1000
                +" hotWindowUs="+(checkWindow?hotUs:-1)+" bytes="+restored.encode().length
                +" dbKiB="+ShuffleRoundStore.path(f.context).length()/1024);
    }

    @Test public void mixedMultiSelectReadsCandidatesOnceAndVerifiesOnlyTheWindow() throws Exception {
        seed(1,50_000,0,1);
        long first=f.db.createAlbum("海边",null,false,null),second=f.db.createAlbum("夏日",null,false,null);
        long blue=f.db.createTag("蓝天"),sun=f.db.createTag("晚霞");
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE media SET rating=id%6");
            for(long album:new long[]{first,second})
                sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT ?,id FROM media WHERE id%4 IN (0,?)",
                        new Object[]{album,album==first?1:2});
            for(long tag:new long[]{blue,sun})
                sql.execSQL("INSERT INTO media_tags(tag_id,media_id) SELECT ?,id FROM media WHERE id%5 IN (0,?)",
                        new Object[]{tag,tag==blue?1:2});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        var scope=new ShuffleScope(Set.of(),true,Map.of(first,false,second,false),Set.of(blue,sun),Set.of());
        var input=new ShuffleSource(f.context,new LibraryQuery()).scoped(scope);
        int mask=1|(1<<5);
        var stop=new CancellationSignal();
        long[] expected=java.util.stream.LongStream.rangeClosed(1,50_000)
                .filter(id->id%4<=2&&id%5<=2&&(id%6==0||id%6==5)).toArray();
        int writes=f.scalar("SELECT total_changes()");
        for(int trial=0;trial<4;trial++){
            var reader=input.fork();
            long start=System.nanoTime();
            long[] ids=reader.read(false,mask,stop).ids();
            long built=System.nanoTime();
            assertArrayEquals(expected,ids);
            long[] window=Arrays.copyOfRange(ids,ids.length/2,ids.length/2+64);
            long at=System.nanoTime();
            var verified=reader.window().verify(window,false,mask,ShuffleEdit.NONE,stop);
            long end=System.nanoTime();
            assertEquals(window.length,verified.size());
            for(long id:window)assertTrue(verified.containsKey(id));
            System.out.println("SHUFFLE multi trial="+trial+" rows=50000 selected="+ids.length
                    +" candidatesUs="+(built-start)/1000+" windowUs="+(end-at)/1000);
        }
        assertEquals(writes,f.scalar("SELECT total_changes()"));
    }

    @Test public void persistedRangeOnLargeLibraryStaysBoundedToAlbumAndTag() throws Exception {
        seed(1,100_000,0,1);
        long album=f.db.createAlbum("收藏企划",null,false,null);
        long tag=f.db.createTag("星空");
        sql.execSQL("INSERT INTO album_items(album_id,media_id) SELECT ?,id FROM media WHERE id%2=0",
                new Object[]{album});
        sql.execSQL("INSERT INTO media_tags(tag_id,media_id) SELECT ?,id FROM media WHERE id%5=0",
                new Object[]{tag});
        var scope=new ShuffleScope("",album,false,tag,0);
        var source=new ShuffleSource(f.context,new LibraryQuery());
        var options=ShuffleSettings.defaults(source).options();
        var prefs=new ShuffleSettings.Store(f.db,source,true);
        var signal=new CancellationSignal();
        var first=new ShuffleSession.Round(source.scoped(scope),null,options);
        prefs.save(first.draw(options,ShuffleHistory.snapshot(),signal));
        try{
            int baseline=f.scalar("SELECT total_changes()");
            for(int i=0;i<6;i++){
                long start=System.nanoTime();
                var saved=new ShuffleSettings.Store(f.db,source,true).load();
                var round=new ShuffleSession.Round(source.scoped(saved.scope()),null,saved.options())
                        .draw(saved.options(),ShuffleHistory.snapshot(),signal);
                long ready=System.nanoTime();
                assertEquals(10_000,round.size());
                for(long id:round.order().ids())assertEquals(0,id%10);
                var page=round.source().window().verify(new long[]{1,2,5,10,100000},false,0,ShuffleEdit.NONE,signal);
                assertEquals(Set.of(10L,100000L),page.keySet());
                System.out.println("SHUFFLE persisted trial="+i+" rows=100000 selected="+round.size()
                        +" readyMs="+(ready-start)/1_000_000);
                saveAndResume("intersect",i,round,signal,true);
            }
            assertEquals(baseline,f.scalar("SELECT total_changes()"));
        }finally{
            f.context.getSharedPreferences("browseState",0).edit().remove(ShuffleSettings.key(new LibraryQuery(),true)).commit();
        }
    }

    @Test @Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void largeGridEditsOnlyDrawAfterExplicitApply()throws Exception{
        var grid=new ShuffleGridTest();
        ShuffleHistory.invalidate();
        try{
            for(int n:new int[]{50_000,100_000}){
                int first=n==50_000?1:50_001;
                seed(first,n,0,1);
                // Any ID can be drawn. Register bounded batches outside the timed section.
                for(int start=first;start<=n;start+=1000){
                    String[] uris=new String[Math.min(1000,n-start+1)];
                    for(int j=0;j<uris.length;j++)uris[j]=STORE+(start+j);
                    ThumbnailInputs.register(f.context,uris);
                }
                ShuffleMemoryTest.clear(f.db);
                f.context.getSharedPreferences("browseState",0).edit().clear().commit();
                try(var host=grid.openScope(new LibraryQuery())){
                    var c=host.get().controller;
                    ShuffleGridTest.steady(c);
                    assertEquals(n,c.session.round.size());
                    for(int i=0;i<6;i++){
                        var old=c.session.round;
                        long generation=c.session.number;
                        ShuffleMemoryTest.drain();
                        long start=System.nanoTime();
                        var draft=ShuffleGridTest.rangePanel(c);
                        GalleryInteractionTest.layout(draft,360,700);
                        long opened=System.nanoTime();
                        ShufflePanelTest.selectOption(draft,"评级","5 星");
                        SettingsLayoutTest.text(draft,"重置").performClick();
                        SettingsLayoutTest.text(draft,"取消").performClick();
                        assertSame(old,c.session.round);
                        assertEquals(generation,c.session.number);
                        assertFalse(c.loading());
                        var panel=ShuffleGridTest.rangePanel(c);
                        String mode=old.options().independent()?"每叠一张":"每张独立";
                        ShufflePanelTest.selectOption(panel,"堆叠",mode);
                        assertSame(old,c.session.round);
                        var button=SettingsLayoutTest.text(panel,"应用并重排");
                        long apply=System.nanoTime();
                        assertTrue(button.performClick());
                        ShuffleGridTest.steady(c);
                        long published=System.nanoTime();
                        assertEquals(generation+1,c.session.number);
                        assertEquals(n,c.session.round.size());
                        assertNotEquals(old.options().independent(),c.session.round.options().independent());
                        assertFalse(c.pager.page.rows.isEmpty());
                        System.out.println("SHUFFLE panel="+n+" trial="+i+" openUs="+(opened-start)/1000
                                +" firstWindowUs="+(published-apply)/1000);
                    }
                }
            }
        }finally{
            ShuffleHistory.invalidate();
            ShuffleMemoryTest.drain();
        }
    }

    @Test public void singlesAndLocalPaths() throws Exception {
        int last=0;
        for(int end:new int[]{10_000,50_000,100_000}) {
            seed(last+1,end,0,1);
            measure("single",end,end,false,false,true);
            last=end;
        }
        measure("sparseFavorites",2,2,true,false,true);
        sql.execSQL("UPDATE media SET uri=?||id||'.jpg'",new Object[]{f.directory.toURI().toASCIIString()});
        measure("localUri",100_000,100_000,false,false,false);
    }

    @Test public void denseStacksUseRealMembersAndBothDrawModes() throws Exception {
        seed(1,100_000,10_000,6);
        measure("dense",100_000,50_000,false,false,true);
        measure("independent",100_000,100_000,false,true,true);
    }

    @Test public void giantStackOnlyHydratesAWindowAndCanHaveTwoFavorites() throws Exception {
        seed(1,50_000,1,50_000);
        measure("oneStack",50_000,1,false,false,true);
        measure("oneStackFavorites",2,1,true,false,true);
    }
}
