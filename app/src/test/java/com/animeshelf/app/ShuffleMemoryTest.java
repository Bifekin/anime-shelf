package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.animeshelf.app.ShuffleGridWindow.Anchor;
import com.animeshelf.app.ShuffleGridWindow.Expansion;
import com.animeshelf.app.ShuffleSession.Options;
import com.animeshelf.app.ShuffleSession.Round;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ShuffleMemoryTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final CancellationSignal stop=new CancellationSignal();

    static void drain(){ShuffleRoundStore.serial(()->true);}
    static void clear(AppDatabase db){
        drain();
        var file=ShuffleRoundStore.path(db.context());
        if(file.exists())SQLiteDatabase.deleteDatabase(file);
    }

    @Before public void start() throws Exception {
        f.setup();
        clear(f.db);
        prefs().edit().clear().commit();
    }
    @After public void close(){drain();f.close();}
    private android.content.SharedPreferences prefs(){
        return f.context.getSharedPreferences("browseState",0);
    }
    private SQLiteDatabase records(){
        drain();
        return SQLiteDatabase.openDatabase(ShuffleRoundStore.path(f.context).getPath(),null,0);
    }
    private ShuffleSession open(){
        var session=new ShuffleSession(f.context,new LibraryQuery(),"全部图片");
        session.settings=new ShuffleSettings.Store(f.db,session.round.source(),true);
        return session;
    }
    private ShuffleSettings.Resume load(ShuffleSession session){
        var resume=session.settings.restore(session.round,stop);
        session.round=resume.round();
        return resume;
    }
    private Round draw(ShuffleSession s,boolean independent){
        var options=new Options(false,0,independent);
        s.round=s.round.draw(options,ShuffleHistory.snapshot(),stop);
        return s.round;
    }
    private static void save(ShuffleSession s,int pos){
        s.remember(new Anchor(s.round.order().gridId(pos),pos,-53),Expansion.NONE,Anchor.TOP);
        drain();
    }
    private static void same(ShuffleOrder expected,ShuffleOrder actual){
        assertNotNull(actual);
        assertEquals(expected.size(),actual.size());
        assertArrayEquals(expected.ids(),actual.ids());
        for(int i=0;i<expected.size();i++){
            assertEquals(expected.stack(i),actual.stack(i));
            assertEquals(expected.representative(i),actual.representative(i));
            assertEquals(expected.gridId(i),actual.gridId(i));
            assertEquals(expected.memberCount(i),actual.memberCount(i));
            for(int k=0;k<expected.memberCount(i);k++)assertEquals(expected.member(i,k),actual.member(i,k));
        }
    }

    @Test public void stablePositionsAndDisplayOverridesSurviveColdReadWithoutRewritingDraw() throws Exception {
        var first=f.media("one.png");
        long b=f.media("two.png").id;
        long stack=new StackRepository(f.db).group(List.of(first.id,b),null);
        for(int i=0;i<12;i++)f.media(i+".jpg");
        for(boolean independent:new boolean[]{false,true}){
            var s=open();
            load(s);
            var r=draw(s,independent);
            var order=r.order();
            int at=order.position(first.id);
            save(s,at);
            long id;
            try(var sql=records()){id=android.database.DatabaseUtils.longForQuery(sql,"SELECT max(id) FROM draws",null);}
            long shown=order.gridId(at)==b?first.id:b;
            order.choose(at,shown);
            s.viewed=at;
            s.displayed(r.source(),order,r.options(),at,shown,false);
            var saved=load(open());
            same(order,saved.round().order());
            assertEquals(order.gridId(at),saved.anchor().member());
            assertEquals(stack,saved.round().order().stack(at));
            save(s,3);
            var again=load(open());
            assertEquals(new Anchor(order.gridId(3),3,-53),again.anchor());
            try(var sql=records()){
                assertEquals(id,android.database.DatabaseUtils.longForQuery(sql,"SELECT max(id) FROM draws",null));
            }
        }
    }

    private static String rc4(int rating)throws Exception{
        return new org.json.JSONObject().put("folder","primary|Test").put("album",0)
                .put("smart",false).put("tag",0).put("group",0).put("favorites",false)
                .put("rating",rating).put("independent",false).toString();
    }

    @Test public void rc4DrawAndCursorResumeWithOriginalChecksumsAndExactStars()throws Exception{
        var s=open();
        var defaults=ShuffleSettings.defaults(s.round.source());
        assertEquals(0,ShuffleSettings.decode(rc4(0),defaults).options().rating());
        assertEquals(1<<5,ShuffleSettings.decode(rc4(5),defaults).options().rating());
        String raw=rc4(4);
        var cfg=ShuffleSettings.decode(raw,defaults);
        assertEquals((1<<4)|(1<<5),cfg.options().rating());
        assertTrue(cfg.scope().children());
        for(int i=0;i<6;i++)f.db.setRating(f.media("old"+i+".png").id,i);
        s.round=new Round(s.round.source().scoped(cfg.scope()),null,cfg.options())
                .draw(cfg.options(),ShuffleHistory.snapshot(),stop);
        assertEquals(2,s.round.size());
        save(s,1);
        // Recreate the rc.4 frame with the literal legacy settings as both checksum inputs.
        try(var records=records();var row=records.rawQuery("SELECT k,epoch FROM draws",null)){
            assertTrue(row.moveToFirst());
            String key=row.getString(0)+":"+row.getLong(1);
            var crc=new java.util.zip.CRC32();
            crc.update((key+raw).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            int config=(int)crc.getValue();
            crc.reset();
            crc.update((key+":"+raw).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            crc.update(s.round.order().encode());
            records.execSQL("UPDATE draws SET settings=?,config_crc=?,checksum=?",
                    new Object[]{raw,config,(int)crc.getValue()});
        }
        var resume=load(open());
        same(s.round.order(),resume.round().order());
        assertEquals(new Anchor(s.round.order().gridId(1),1,-53),resume.anchor());
        assertEquals(cfg,ShuffleSettings.of(resume.round()));
    }

    @Test public void exactZeroAndOrderedMultipleScopesRoundTripWithoutChangingMembership(){
        var first=new LinkedHashSet<>(List.of(25L,21L,23L));
        var scope=new ShuffleScope(Set.of("primary|Test"),false,Map.of(10L,false,18L,true),first,Set.of(7L,9L));
        var opts=new Options(false,1,true);
        var settings=new ShuffleSettings(scope,opts);
        var decoded=ShuffleSettings.decode(settings.encoded(),ShuffleSettings.defaults(open().round.source()));
        assertEquals(settings,decoded);
        assertEquals(List.copyOf(first),List.copyOf(decoded.scope().tags()));
        var reordered=new ShuffleScope(scope.folders(),false,scope.albums(),Set.of(23L,25L,21L),scope.groups());
        assertTrue(settings.sameFilter(new ShuffleSettings(reordered,opts)));
        var noFolders=new ShuffleScope(Set.of(),false,Map.of(),Set.of(),Set.of());
        assertTrue(new ShuffleSettings(noFolders,opts).sameFilter(new ShuffleSettings(ShuffleScope.NONE,opts)));
        assertThrows(IllegalArgumentException.class,()->ShuffleRatings.normalize(64));
        assertThrows(IllegalArgumentException.class,()->ShuffleSettings.decode(rc4(3),settings));
    }

    @Test public void rc2PreferencesAreAdoptedOnceAndNeverCrossCatalogReplacement() throws Exception {
        var media=f.media("favorite.png");
        f.db.setFavorite(media.id,true);
        var cfg=new ShuffleSettings(ShuffleScope.NONE,new Options(true,0,true));
        prefs().edit().putString("shuffle.home",cfg.encoded()).commit();
        var s=open();
        assertNull(load(s).round().order());
        assertEquals(cfg,ShuffleSettings.of(s.round));
        s.round=s.round.draw(cfg.options(),ShuffleHistory.snapshot(),stop);
        save(s,0);
        assertEquals(cfg,ShuffleSettings.of(load(open()).round()));
        var db=f.db.getWritableDatabase();
        long epoch;
        db.beginTransaction();
        try{
            epoch=f.db.stageFileEpoch(db);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        f.db.publishFileEpoch(epoch);
        // Kill after the main transaction commits but before preferences are cleared.
        assertThrows(IllegalArgumentException.class,()->load(open()));
        ShuffleSettings.libraryReplaced(f.db);
        drain();
        try(var sql=records()){
            assertEquals(0,android.database.DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM pieces",null));
        }
        prefs().edit().clear().commit();
        assertThrows(IllegalArgumentException.class,()->load(open()));
        var reset=open();
        draw(reset,false);
        save(reset,0);
        assertFalse(load(open()).round().options().favorites());
    }

    @Test public void resumedOrderIsIndependentOfTimeZoneAndExtraMatches() throws Exception {
        for(int n=1;n<=40;n++)f.media(n+".jpg");
        var session=open();
        var first=draw(session,false);
        save(session,23);
        var zone=TimeZone.getDefault();
        try{
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofDays(8));
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"));
            var restored=load(open());
            same(first.order(),restored.round().order());
            assertEquals(new Anchor(first.order().gridId(23),23,-53),restored.anchor());
            f.media("new.png");
            assertSame(first.order(),first.intersect(23,stop).order());
        }finally{TimeZone.setDefault(zone);}
    }

    @Test public void memberPageAndOuterAnchorResumeTogether() throws Exception {
        var members=new ArrayList<Long>();
        for(int n=0;n<7;n++)members.add(f.media(n+".png").id);
        long stack=new StackRepository(f.db).group(members,null);
        long outside=f.media("outside.jpg").id;
        for(boolean independent:new boolean[]{false,true}){
            var session=open();
            load(session);
            var order=draw(session,independent).order();
            var expansion=new Expansion(stack,members.get(1),true);
            var first=new Anchor(members.get(3),3,-22);
            var parent=new Anchor(outside,order.position(outside),-39);
            session.remember(first,expansion,parent);
            var saved=load(open());
            assertEquals(parent,saved.parent());
            assertEquals(first,saved.anchor());
            assertEquals(expansion,saved.expansion());
            var layout=new ShuffleGridWindow.Layout(saved.round().order(),saved.expansion());
            assertEquals(7,layout.size);
            assertEquals(3,saved.anchor().resolve(layout));
            assertEquals(-1,layout.locate(outside));
        }
    }

    @Test public void newImagesWaitAndRemovedFocusFallsForwardThenBackward() throws Exception {
        for(int i=0;i<9;i++)f.media(i+".jpg");
        var session=open();
        var old=draw(session,false).order();
        save(session,4);
        long extra=f.media("extra.png").id;
        assertArrayEquals(old.ids(),load(open()).round().order().ids());
        var db=f.db.getWritableDatabase();
        db.execSQL("UPDATE media SET hidden=1 WHERE id="+old.gridId(4));
        db.execSQL("UPDATE media SET offline=1 WHERE id="+old.gridId(1));
        var saved=load(open());
        var next=saved.round().order();
        assertEquals(7,next.size());
        assertEquals(-1,next.position(extra));
        assertEquals(old.gridId(5),saved.anchor().member());
        assertEquals(-53,saved.anchor().offset());
        db.execSQL("UPDATE media SET hidden=1 WHERE id IN ("+old.gridId(5)+","+old.gridId(6)+","+old.gridId(7)+","+old.gridId(8)+")");
        assertEquals(old.gridId(3),load(open()).anchor().member());
    }

    @Test public void corruptedDrawRecoversOnlySameScopeAndDoesNotAcceptLateCursor() throws Exception {
        for(int i=0;i<12;i++)f.media(i+".jpg");
        var old=open();
        var one=draw(old,false).order();
        save(old,2);
        var recent=open();
        load(recent);
        var fresh=draw(recent,false).order();
        save(recent,7);
        save(old,3);
        var restored=load(open());
        same(fresh,restored.round().order());
        assertEquals(7,restored.anchor().position());
        try(var sql=records()){
            sql.execSQL("UPDATE draws SET bytes=2147483647 WHERE id=(SELECT max(id) FROM draws)");
        }
        same(one,load(open()).round().order());
        try(var sql=records()){sql.execSQL("DELETE FROM pieces");}
        var bad=assertThrows(ShuffleSettings.Damaged.class,()->load(open()));
        assertNull(bad.base.order());
        assertEquals(new Options(false,0,false),bad.base.options());
    }

    @Test public void brokenSnapshotCannotMaskADeletedFilter() throws Exception {
        var m=f.media("sky.png");
        long tag=f.db.createTag("蓝天");
        f.db.addTagToMedia(m.id,tag,"MANUAL",1);
        var s=open();
        var cfg=new ShuffleScope("",0,false,tag,0);
        s.round=new Round(s.round.source().scoped(cfg),null,s.round.options());
        draw(s,false);
        save(s,0);
        try(var sql=records()){sql.execSQL("DELETE FROM pieces");}
        var bad=assertThrows(ShuffleSettings.Damaged.class,()->load(open()));
        assertEquals("蓝天",bad.base.source().names().tag());
        f.db.getWritableDatabase().execSQL("DELETE FROM tags WHERE id="+tag);
        var attempt=open();
        assertThrows(IllegalArgumentException.class,()->load(attempt));
        assertTrue(attempt.settings.hasSaved());
    }

    @Test public void splitCannotRestoreTheDiscardedBranchOrDuplicateAFlatCard(){
        var order=new ShuffleOrder(new long[]{1,2,3,4},new long[]{3,3,3,3},false,
                new Random(4),new long[0],new long[0],()->{});
        order.choose(0,3);
        var split=order.reconcile(new long[]{1,2,3,4},new long[]{3,3,7,7},0,()->{});
        var saved=ShuffleOrder.decode(split.encode(),false,()->{});
        assertEquals(1,saved.size());
        assertEquals(2,saved.memberTotal());
        assertEquals(-1,saved.position(1));
        assertEquals(-1,saved.position(2));
        assertEquals(0,saved.position(3));
        assertEquals(0,saved.position(4));
        byte[] duplicate=ByteBuffer.allocate(24).putInt(2).putInt(2).putLong(8).putLong(8).array();
        assertThrows(IllegalArgumentException.class,()->ShuffleOrder.decode(duplicate,true,()->{}));
        assertThrows(IllegalArgumentException.class,()->ShuffleOrder.decode(duplicate,false,()->{}));
        byte[] huge=ByteBuffer.allocate(8).putInt(1).putInt(Integer.MAX_VALUE).array();
        assertThrows(IllegalArgumentException.class,()->ShuffleOrder.decode(huge,false,()->{}));
        assertThrows(OperationCanceledException.class,()->ShuffleOrder.decode(split.encode(),false,
                ()->{throw new OperationCanceledException();}));
    }

    @Test public void interruptedNewDrawRollsBackAndUnpublishedVersionCannotBePersisted() throws Exception {
        long a=f.media("one.jpg").id,b=f.media("two.jpg").id;
        new StackRepository(f.db).group(List.of(a,b),null);
        for(int i=0;i<10;i++)f.media(i+".jpg");
        var s=open();
        var first=draw(s,false).order();
        long original=first.gridId(first.position(a));
        save(s,0);
        first.choose(first.position(a),original==a?b:a);
        save(s,1);
        assertEquals(original,load(open()).round().order().gridId(first.position(a)));
        try(var sql=records()){
            sql.execSQL("CREATE TRIGGER interrupted BEFORE INSERT ON pieces BEGIN SELECT RAISE(ABORT,'stop'); END");
        }
        draw(s,true);
        save(s,3);
        var restored=load(open());
        assertFalse(restored.round().options().independent());
        assertEquals(1,restored.anchor().position());
        assertEquals(original,restored.round().order().gridId(first.position(a)));
    }
}
