package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PersonalSettingsTest {
    private AppDatabase db;
    private AssistStore store;
    private SQLiteDatabase sql;

    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();
        db=AppDatabase.get(RuntimeEnvironment.getApplication());
        store=new AssistStore(db);
        sql=store.db();
    }

    @Test public void batchKeepsThreeStatesAndOnlyMutatesChangedIds(){
        long a=db.createTag("地雷系"),b=db.createTag("洛丽塔");
        var both=List.of(a,b,a);
        assertEquals(0,PersonalSettings.save(store,both,null,1));
        assertTrue(PersonalSettings.load(store).isEmpty());
        assertEquals(2,PersonalSettings.save(store,both,true,2));
        String stamp=AssistRecommendationCache.revision(sql);
        assertEquals(0,PersonalSettings.save(store,both,true,2));
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        assertEquals(1,PersonalSettings.save(store,List.of(a),false,null));
        assertEquals(new PersonalSettings.Config(false,2),PersonalSettings.load(store).get(a));
        store.personal(a,true);
        assertEquals(.50f,PersonalSettings.load(store).get(a).threshold(),0f);
        assertEquals(1,PersonalSettings.save(store,List.of(a),null,1));
        assertEquals(.70f,PersonalSettings.load(store).get(a).threshold(),0f);
        assertEquals(.50f,PersonalSettings.load(store).get(b).threshold(),0f);
        assertTrue(db.renameTag(a,"自定义",false));
        assertEquals(new PersonalSettings.Config(true,1),PersonalSettings.load(store).get(a));
        db.deleteTag(a);
        long again=db.createTag("自定义");
        assertNotEquals(a,again);
        assertFalse(PersonalSettings.load(store).containsKey(again));
        assertEquals(Map.of(b,new PersonalSettings.Config(true,2)),PersonalSettings.load(store));
    }

    @Test public void invalidTagTypesCanBeDisabledButNotEnabled(){
        long role=db.createTag("角色名"),artist=db.createTag("画师:某人"),rating=db.createTag("R-15");
        long inferred=db.createTag("hatsune miku"),mapped=db.createTag("画师别名");
        var ids=List.of(role,artist,rating,inferred,mapped);
        assertEquals(1,PersonalSettings.save(store,List.of(role),true,1));
        TagGroups groups=new TagGroups(db);
        groups.add(groups.create("角色"),role);
        store.map("artist:kantoku",mapped);
        assertEquals(0,PersonalSettings.save(store,ids,true,2));
        assertEquals(Map.of(role,new PersonalSettings.Config(true,1)),PersonalSettings.load(store));
        assertEquals(1,PersonalSettings.save(store,List.of(role),false,null));
        assertEquals(new PersonalSettings.Config(false,1),PersonalSettings.load(store).get(role));
    }

    @Test public void abortedBatchLeavesNoPartialState(){
        long first=db.createTag("first"),second=db.createTag("second");
        sql.execSQL("CREATE TRIGGER fail_save BEFORE INSERT ON assist_personal WHEN NEW.tag_id="+second
                +" BEGIN SELECT RAISE(ABORT,'batch_failure'); END");
        String before=AssistRecommendationCache.revision(sql);
        try{
            PersonalSettings.save(store,List.of(first,second),true,1);
            fail("Expected rollback");
        }catch(android.database.SQLException expected){
            assertTrue(expected.getMessage().contains("batch_failure"));
        }
        assertTrue(PersonalSettings.load(store).isEmpty());
        assertEquals(before,AssistRecommendationCache.revision(sql));
    }

    @Test public void rapidChangesDoNotAcceptStaleCatalog(){
        long tag=db.createTag("已核对");
        var old=AssistRecommendationCache.reviewRevision(store);
        for(int i=0;i<20;i++){
            var current=AssistRecommendationCache.reviewRevision(store);
            assertEquals(1,PersonalSettings.saveChecked(store,List.of(tag,tag),i%2==1,i%3,current));
        }
        assertEquals(new PersonalSettings.Config(true,1),PersonalSettings.load(store).get(tag));
        try{
            PersonalSettings.saveChecked(store,List.of(tag),false,2,old);
            fail("A stale target must not replace the latest decision");
        }catch(IllegalStateException expected){
            assertTrue(expected.getMessage().contains("已变化"));
        }
        assertEquals(new PersonalSettings.Config(true,1),PersonalSettings.load(store).get(tag));
    }

    @Test public void unknownArchiveVersionCannotSupplyImplicitConsent()throws Exception{
        try(SQLiteDatabase legacy=SQLiteDatabase.create(null)){
            legacy.execSQL("CREATE TABLE assist_personal(tag_id INTEGER PRIMARY KEY,enabled INTEGER NOT NULL)");
            legacy.execSQL("CREATE TABLE tags(id INTEGER PRIMARY KEY,name TEXT NOT NULL)");
            legacy.execSQL("INSERT INTO tags VALUES(1,'JK')");
            legacy.setVersion(37);
            PersonalSettings.prepareArchive(legacy,36);
            assertEquals(0,legacy.compileStatement("SELECT COUNT(*) FROM assist_personal").simpleQueryForLong());
        }
    }

    @Test public void oldDatabaseUsesOnlyOriginalOrdinaryNamesAndCarriesDecisionsOnce(){
        long old=db.createTag("jk"),disabled=db.createTag("JK"),role=db.createTag("Jk");
        long linkedArtist=db.createTag("jK"),partial=db.createTag("JK2"),enabled=db.createTag("普通图片");
        TagGroups groups=new TagGroups(db);
        groups.add(groups.create("角色"),role);
        store.map("artist:kantoku",linkedArtist);
        sql.execSQL("DROP TRIGGER assist_rank_personal_stack");
        sql.execSQL("DROP TABLE assist_personal");
        sql.execSQL("CREATE TABLE assist_personal(tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE,enabled INTEGER NOT NULL)");
        sql.execSQL("INSERT INTO assist_personal VALUES(?,0),(?,1)",new Object[]{disabled,enabled});
        sql.setVersion(36);
        db.close();
        sql=store.db();
        assertEquals(AppDatabase.DB_VERSION,sql.getVersion());
        assertEquals(Map.of(old,new PersonalSettings.Config(true,0),disabled,new PersonalSettings.Config(false,0),
                enabled,new PersonalSettings.Config(true,0)),PersonalSettings.load(store));
        assertFalse(PersonalSettings.load(store).containsKey(partial));
        assertEquals(.60f,PersonalSettings.load(store).get(old).threshold(),0f);
        db.deleteTag(old);
        long replacement=db.createTag("jk");
        db.close();
        assertFalse(PersonalSettings.load(store).containsKey(replacement));
        assertEquals(2,PersonalSettings.load(store).size());
    }

    @Test public void freshNamesAndAliasesNeverEnableAutomatically(){
        long id=db.createTag("JK");
        assertTrue(db.renameTag(id,"女士校服",true));
        long other=db.createTag("jk");
        assertTrue(db.renameTag(other,"Jk",false));
        db.close();
        assertTrue(PersonalSettings.load(store).isEmpty());
    }

    @Test public void stackChangesExpireOnlyTheEnabledExamples(){
        Models.MediaItem item=new Models.MediaItem();
        item.name="a.png";item.uri="content://personal/a";item.relativePath="Pictures/";
        long photo=db.upsertMedia(item),tag=db.createTag("地雷系");
        db.addTagToMedia(photo,tag,"MANUAL",1);
        String initial=AssistRecommendationCache.revision(sql);
        sql.execSQL("UPDATE media SET stack_id=1 WHERE id="+photo);
        assertEquals(initial,AssistRecommendationCache.revision(sql));
        store.personal(tag,true);
        String enabled=AssistRecommendationCache.revision(sql);
        sql.execSQL("UPDATE media SET stack_id=1 WHERE id="+photo);
        assertEquals(enabled,AssistRecommendationCache.revision(sql));
        sql.execSQL("UPDATE media SET stack_id=0 WHERE id="+photo);
        assertNotEquals(enabled,AssistRecommendationCache.revision(sql));
        store.personal(tag,false);
        String disabled=AssistRecommendationCache.revision(sql);
        sql.execSQL("UPDATE media SET stack_id=2 WHERE id="+photo);
        assertEquals(disabled,AssistRecommendationCache.revision(sql));
    }
}
