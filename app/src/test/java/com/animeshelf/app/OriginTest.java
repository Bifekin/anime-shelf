package com.animeshelf.app;

import android.database.DatabaseUtils;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.charset.StandardCharsets;
import org.json.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static com.animeshelf.app.OriginRules.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class OriginTest {
    private final StackRepositoryTest fixture=new StackRepositoryTest();
    private AppDatabase db;
    private OriginStore store;
    @Before public void setup() throws Exception {
        fixture.prepare();
        db=fixture.db;
        store=new OriginStore(db);
    }
    private long add(String name,String folder){
        return fixture.image(name,folder,1700000000000L,30,40,32).id;
    }
    private void set(long id,String key){
        store.manual(store.config(),List.of(store.get(id)),key);
    }
    private static LibraryQuery query(String... keys){
        SmartRule rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("origin","in",new JSONArray(Arrays.asList(keys)).toString()));
        rule.validate();
        LibraryQuery q=new LibraryQuery();
        q.mode="smart";q.rule=rule.toJson();
        return q;
    }

    @Test public void incrementalScannerUsesExistingBytesAndNeverRunsOnStableRescan() throws Exception {
        OriginRules before=store.config();
        store.save(before,new JSONObject().put("rules",new JSONArray()
                .put(new OriginRules.Rule("prefix","sample_","x",false,true).json())));
        java.io.File file=new java.io.File(fixture.context.getFilesDir(),"sample_one.jpg");
        java.nio.file.Files.write(file.toPath(),new byte[]{1,2,3,4});
        Models.MediaItem m=new Models.MediaItem();
        m.uri=file.toURI().toASCIIString();
        m.path=file.getPath();m.name=file.getName();m.mime="image/jpeg";m.volume="primary";m.relativePath="Art/";
        m.size=file.length();m.dateModified=file.lastModified();
        MediaScanner scanner=new MediaScanner(fixture.context,db);
        assertEquals(1,scanner.indexBatch(List.of(m),1L));
        var first=store.get(m.id);
        assertEquals("x",first.current().platform());
        assertEquals(1,scanner.indexBatch(List.of(m),2L));
        assertEquals(first,store.get(m.id));
        assertEquals(0,scanner.mediaOpenCount.get());
        assertEquals(0,scanner.metadataSidecarReads);
        db.setRating(m.id,3);
        db.addTagToMedia(m.id,"test","MANUAL",1);
        assertEquals(1,scanner.indexBatch(List.of(m),3L));
        assertEquals(first,store.get(m.id));
    }

    @Test public void onlyDependentStatsExpireAndNamesAreStable() throws Exception {
        String key="custom_"+UUID.randomUUID().toString().replace("-","");
        JSONObject cfg=new JSONObject().put("custom",new JSONObject().put(key,"Sketch"));
        store.save(store.config(),cfg);
        long id=add("page.jpg","Gallery/");
        long source=db.createAlbum("Source",null,true,query(key).rule);
        long other=db.createAlbum("Favorites",null,true,"{\"favorite\":true}");
        db.getAlbums();
        assertEquals(0,db.getAlbum(source).count);
        set(id,key);
        for(Models.Album album:db.getAlbumDefinitions(true)){
            if(album.id==source)assertTrue(album.statsStale);
            if(album.id==other)assertFalse(album.statsStale);
        }
        assertEquals(1,db.getAlbum(source).count);
        cfg.getJSONObject("custom").put(key,"Drawings");
        store.save(store.config(),cfg);
        assertEquals(1,db.getAlbum(source).count);
        assertEquals("Drawings",store.config().label(fixture.context,key));
        assertEquals(2,store.references(key,store.config()));
        assertThrows(IllegalStateException.class,()->store.save(store.config(),new JSONObject()));
    }

    @Test public void existingDigestHintsNeverLeakOrOverwrite() throws Exception {
        long a=add("a.jpg","A/"),b=add("b.jpg","B/"),c=add("c.jpg","C/");
        store.sql.execSQL("UPDATE media SET hash=?",new String[]{"d".repeat(64)});
        set(a,"pixiv");set(b,"x");
        assertNull(store.duplicateHint(store.get(c)));
        store.sql.execSQL("UPDATE media SET hidden=1 WHERE id="+b);
        assertEquals("pixiv",store.duplicateHint(store.get(c)));
        assertNull(store.get(c).current());
        store.sql.execSQL("UPDATE media SET offline=1 WHERE id="+a);
        assertNull(store.duplicateHint(store.get(c)));
        store.sql.execSQL("UPDATE media SET hidden=0,offline=0");
        store.sql.execSQL("CREATE TEMP TABLE merge_members(id INTEGER PRIMARY KEY)");
        store.sql.execSQL("INSERT INTO merge_members SELECT id FROM media");
        OriginStore.suggestMerged(store.sql,c);
        assertNull(store.get(c).current());
        set(b,"pixiv");
        OriginStore.suggestMerged(store.sql,c);
        assertEquals(HINT,store.get(c).current().state());
        assertEquals(List.of(c),query(UNKNOWN).ids(db));
        set(c,UNKNOWN);
        OriginStore.suggestMerged(store.sql,c);
        assertTrue(store.get(c).locked());
    }

    @Test public void versionThirtyUpgradeLeavesOriginalRowsAndStartsEmpty() {
        long id=add("old.jpg","A/");
        db.setFavorite(id,true);
        store.sql.execSQL("DROP TABLE media_origin");
        store.sql.execSQL("DROP TABLE origin_config");
        db.onUpgrade(store.sql,30,31);
        assertTrue(db.getMedia(id).favorite);
        assertNull(store.get(id).current());
        assertTrue(store.config().enabled);
        assertNull(OriginHistory.resume(store,store.config()));
    }

    @Test public void checkpointIsAtomicAndStalePlansCannotCommit() throws Exception {
        long id=add("art.jpg","A/");
        store.save(store.config(),new JSONObject().put("rules",new JSONArray().put(
                new Rule("folder","primary|A","pixiv",true,true).json())));
        var config=store.config();
        var history=new OriginHistory(store,config,"primary|A",true,false);
        assertThrows(IllegalStateException.class,()->history.run(true,null,()->false,n->{}));
        history.run(false,null,()->false,n->{});
        store.sql.execSQL("CREATE TEMP TRIGGER fail_batch BEFORE INSERT ON media_origin"
                +" BEGIN SELECT RAISE(ABORT,'simulated disk failure'); END");
        try{
            assertThrows(android.database.SQLException.class,()->history.run(true,null,()->false,n->{}));
            assertNull(store.get(id).current());
            assertEquals(0,OriginHistory.resume(store,config).cursor);
        }finally{store.sql.execSQL("DROP TRIGGER fail_batch");}
        OriginHistory.resume(store,config).run(true,null,()->false,n->{});
        assertEquals("pixiv",store.get(id).current().platform());
        var old=store.get(id);
        store.sql.execSQL("UPDATE media SET name='moved.png' WHERE id="+id);
        assertEquals(0,store.commit(config,List.of(new OriginStore.Change(old,null)),null,false));
        assertEquals("pixiv",store.get(id).current().platform());
        var stale=new OriginHistory(store,config,"",true,true);
        stale.run(false,null,()->false,n->{});
        store.save(config,new JSONObject().put("enabled",false));
        assertThrows(IllegalStateException.class,()->stale.run(true,null,()->false,n->{}));
        FileJobs.invalidateLibrary(fixture.context);
        assertThrows(IllegalStateException.class,()->set(id,"x"));
    }

    @Test public void conservativeNamesVolumeBoundariesAndMetadata() throws Exception {
        var rules=new JSONArray()
                .put(new Rule("folder","primary|Pictures","other",true,true).json())
                .put(new Rule("folder","primary|Pictures/Pixiv/","pixiv",true,true).json())
                .put(new Rule("word","sample","fantia",false,false).json())
                .put(new Rule("glob","Art_??_*","lofter",false,true).json());
        var cfg=new JSONObject().put("rules",rules).put("prefixAuto",true);
        var batch=new OriginRules(cfg.toString()).new Batch(fixture.context);
        assertEquals("pixiv",batch.match("primary","Downloads","PiXiV_123456789_p0 (2).jpg",Set.of()).platform());
        assertEquals(HINT,batch.match("primary","Downloads","123456789_p0 (1).png",Set.of()).state());
        for(String name:List.of("123456789.jpg","IMG_0001.jpg","random.jpg"))
            assertNull(batch.match("primary","Downloads",name,Set.of()));
        assertEquals("pixiv",batch.match("primary","Pictures/Pixiv/sub","wallpaper.jpg",Set.of()).platform());
        assertEquals("other",batch.match("primary","Pictures/PixivBackup","wallpaper.jpg",Set.of()).platform());
        assertEquals(HINT,batch.match("SD","Pictures/Pixiv","wallpaper.jpg",Set.of()).state());
        assertNull(batch.match("SD","Pictures/PixivBackup","wallpaper.jpg",Set.of()));
        assertEquals(HINT,batch.match("SD","Test","sample.png",Set.of()).state());
        assertEquals("lofter",batch.match("SD","Test","ART_37_done.jpg",Set.of()).platform());
        assertEquals(CONFLICT,batch.match("primary","Pictures/Pixiv","wallpaper.jpg",Set.of("x")).state());
        assertEquals(HINT,new OriginRules("{}").new Batch(fixture.context).match("primary","out","pixiv_123456789_p0.jpg",Set.of()).state());
        rules.put(new Rule("folder","primary|Pictures/Pixiv","x",false,true).json());
        assertThrows(IllegalArgumentException.class,()->new OriginRules(cfg.toString()));

        String xmp="<rdf:RDF xmlns:rdf=\""+XmpCodec.RDF+"\" xmlns:dc=\""+XmpCodec.DC+"\"><rdf:Description>"
                +"<dc:source>https://www.pixiv.net/artworks/123456789</dc:source>"
                +"<dc:source>https://pixiv.net.example.org/a</dc:source>"
                +"<dc:source>https://pixiv.net@x.com/</dc:source></rdf:Description></rdf:RDF>";
        var read=XmpCodec.read(xmp.getBytes(StandardCharsets.UTF_8));
        assertEquals(Set.of("www.pixiv.net","pixiv.net.example.org"),read.sourceHosts);
        assertEquals("pixiv",hostPlatform("www.Pixiv.net"));
        assertNull(hostPlatform("pixiv.net.example.org"));
        assertNull(hostPlatform("badpixiv.net"));
        for(String host:List.of("x.com","twitter.com","danbooru.donmai.us","gelbooru.com","fanbox.cc",
                "fantia.jp","weibo.com","bilibili.com","lofter.com")){
            assertNotNull(hostPlatform(host));
            assertNull(hostPlatform(host+".example.org"));
        }
    }

    @Test public void manualUnknownSurvivesMovesRulesAndStaleWrites(){
        long id=add("a.jpg","Downloads/");
        var rules=store.config();
        assertEquals(0,store.recognize(List.of(id),Map.of()));
        assertNull(store.get(id).current());
        long rev=LibrarySchema.readLibraryRevision(store.sql);
        assertEquals(1,store.recognize(List.of(id),Map.of(id,Set.of("x"))));
        var old=store.get(id);
        assertEquals(0,store.recognize(List.of(id),Map.of()));
        set(id,UNKNOWN);
        assertEquals(0,store.commit(rules,List.of(new OriginStore.Change(old,null)),null,false));
        assertEquals(0,store.recognize(List.of(id),Map.of(id,Set.of("pixiv"))));
        assertTrue(store.get(id).locked());
        assertEquals(List.of(id),query(UNKNOWN).ids(db));
        set(id,null);
        assertEquals("x",store.get(id).current().platform());
        assertEquals(rev,LibrarySchema.readLibraryRevision(store.sql));
        set(id,"pixiv");
        store.sql.execSQL("UPDATE media SET name='new.jpg',relative_path='New/' WHERE id="+id);
        assertEquals(0,store.recognize(List.of(id),Map.of()));
        assertEquals("pixiv",store.get(id).current().platform());
        store.sql.execSQL("UPDATE media SET deleted=1 WHERE id="+id);
        assertEquals(0,query("pixiv").count(db));
        assertTrue(store.get(id).locked());
        store.sql.execSQL("UPDATE media SET deleted=0 WHERE id="+id);
        assertEquals(1,query("pixiv").count(db));
        var replacement=db.getMedia(id);
        replacement.size++;
        db.upsertMedia(replacement);
        assertNull(store.get(id).current());
        set(id,"other");
        store.sql.execSQL("DELETE FROM media WHERE id="+id);
        assertEquals(0,DatabaseUtils.longForQuery(store.sql,"SELECT COUNT(*) FROM media_origin",null));
    }

    @Test public void filterBeforeStackAndHideUnconfirmed() throws Exception {
        long first=add("1.jpg","A/"),second=add("2.jpg","A/"),third=add("3.jpg","A/"),none=add("4.jpg","B/");
        fixture.stacks.group(List.of(first,second,third),null);
        set(first,"x");set(second,"pixiv");set(third,"pixiv");
        LibraryQuery q=query("pixiv");q.foldStacks=true;
        assertEquals(1,q.count(db));
        var cover=q.page(db,0,10).get(0);
        assertEquals(2,cover.stackVisibleCount);
        assertNotEquals(first,cover.id);
        assertEquals(4,query("pixiv","x",UNKNOWN).count(db));
        assertEquals(List.of(none),query(UNKNOWN).ids(db));
        store.recognize(List.of(none),Map.of(none,Set.of("x","pixiv")));
        assertEquals(List.of(none),query(UNKNOWN).ids(db));
        SmartRule rule=SmartRule.fromJson(q.rule);
        rule.conditions.add(new SmartRule.Condition("favorite","eq","1"));
        q.rule=rule.toJson();
        db.setFavorite(third,true);
        assertEquals(List.of(third),q.ids(db));
        assertEquals(1,q.page(db,0,10).get(0).stackVisibleCount);
        assertFalse(new LibraryQuery().browse(db).select("m.id").contains("media_origin"));
    }

    @Test public void previewResumeAndDisabledScan() throws Exception {
        store.sql.execSQL("WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM s WHERE n<431)"
                +" INSERT INTO media(uri,name,volume,folder_key,relative_path) SELECT 'test:'||n,n||'.jpg','primary','A','A/' FROM s");
        JSONObject config=new JSONObject().put("rules",new JSONArray().put(new Rule("folder","primary|A","pixiv",true,true).json()));
        store.save(store.config(),config);
        OriginRules rules=store.config();
        var scan=new OriginHistory(store,rules,"primary|A",true,false);
        scan.run(false,null,()->false,n->{});
        assertEquals(431,scan.automatic);
        assertEquals(0,query("pixiv").count(db));
        AtomicBoolean stop=new AtomicBoolean();
        scan.run(true,null,stop::get,n->stop.set(true));
        assertEquals(200,query("pixiv").count(db));
        set(250,"x");
        var resumed=OriginHistory.resume(new OriginStore(db),rules);
        assertNotNull(resumed);
        resumed.run(true,null,()->false,n->{});
        assertEquals(430,query("pixiv").count(db));
        assertEquals(List.of(250L),query("x").ids(db));
        assertNull(OriginHistory.resume(store,rules));
        store.save(rules,config.put("enabled",false));
        long id=add("a.jpg","A/");
        assertEquals(0,store.recognize(List.of(id),Map.of()));
        set(id,"pixiv");
        assertTrue(store.get(id).locked());
    }
}
