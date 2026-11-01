package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagGroupShortcutsTest {
    Context c;AppDatabase db;TagGroups groups;long a,b,d;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);groups=new TagGroups(db);a=db.createTag("固定");b=db.createTag("常用");d=db.createTag("最近");}
    long scalar(String sql){return db.getReadableDatabase().compileStatement(sql).simpleQueryForLong();}
    void usage(){for(int i=0;i<3;i++)TagGroups.recordUse(db,b,100);TagGroups.recordUse(db,d,200);}
    @Test public void dynamicListsDeduplicateWithoutBecomingFixedMembers(){
        usage();long group=groups.saveDefinition(0,"组",Collections.singleton(a),0,0);assertEquals(Collections.singletonList(a),groups.shortcuts(group));groups.saveDefinition(group,"组",Collections.singleton(a),1,2);assertEquals(Arrays.asList(a,d,b),groups.shortcuts(group));assertEquals(1,groups.get(group).count);assertEquals(a,groups.tags(group,"",0).get(0).id);groups.saveDefinition(group,"组",Collections.singleton(a),0,0);assertEquals(Collections.singletonList(a),groups.shortcuts(group));
    }
    @Test public void failedDefinitionSaveIsAtomicAndNeverOverwritesAnotherGroup(){
        long group=groups.saveDefinition(0,"甲",Collections.singleton(a),2,3),other=groups.saveDefinition(0,"乙",Collections.singleton(b),0,0);
        try{groups.saveDefinition(group,"乙",Collections.singleton(d),5,5);fail();}catch(IllegalArgumentException expected){}assertEquals("甲",groups.get(group).name);assertEquals(2,groups.get(group).recentCount);assertEquals(a,groups.tags(group,"",0).get(0).id);
        try{groups.saveDefinition(group,"甲",Collections.singleton(999999L),0,0);fail();}catch(IllegalArgumentException expected){}assertEquals(3,groups.get(group).frequentCount);
        try{groups.saveDefinition(0,"乙",Collections.singleton(d),0,0);fail();}catch(IllegalArgumentException expected){}assertEquals(2,groups.groups().size());assertEquals(b,groups.tags(other,"",0).get(0).id);
    }
    @Test public void onlySuccessfulManualAssignmentsContributeToUsage()throws Exception{
        Models.MediaItem m=new Models.MediaItem();m.name="one.jpg";m.uri="content://shortcuts/1";long image=db.upsertMedia(m);TagDraft draft=TagDraft.load(db,Collections.singletonList(image));draft.toggle(a,false);draft.toggle(a,false);assertEquals(0,draft.commit(c,null));assertEquals(0,scalar("SELECT COUNT(*) FROM tag_usage"));draft.toggle(a,false);assertEquals(1,draft.commit(c,null));assertEquals(1,scalar("SELECT use_count FROM tag_usage WHERE tag_id="+a));
        new LibraryOps(c).edit(Collections.singletonList(image),"手动添加",id->db.addTagToMedia(id,a,"MANUAL",1),null);assertEquals(1,scalar("SELECT use_count FROM tag_usage WHERE tag_id="+a));
        File xmpDir=new File(c.getCacheDir(),"usage-xmp");xmpDir.mkdirs();db.getWritableDatabase().execSQL("UPDATE media SET path=? WHERE id=?",new Object[]{new File(xmpDir,"one.jpg").getAbsolutePath(),image});Files.write(new File(xmpDir,"one.xmp").toPath(),XmpCodec.write(null,Arrays.asList(db.getTag(a).name,db.getTag(b).name),0,false));assertTrue(new SidecarManager(c,db).importSidecar(db.getMedia(image),true));assertEquals(1,scalar("SELECT COUNT(*) FROM tag_usage"));
        TagDraft cancelled=TagDraft.load(db,Collections.singletonList(image));cancelled.add("取消");TaskUi.Progress p=new TaskUi.Progress(null,null);p.cancelled=true;try{cancelled.commit(c,p);fail();}catch(Exception expected){}assertEquals(1,scalar("SELECT COUNT(*) FROM tag_usage"));
    }
    @Test public void backupRetainsOptionsAndUsage()throws Exception{
        usage();long group=groups.saveDefinition(0,"组",Collections.singleton(a),1,2);List<Long> before=groups.shortcuts(group);c.getSharedPreferences("display",0).edit().putInt("tagEditorCurrentLayout",3).putInt("tagEditorAllLayout",4).putInt("tagEditorGroupLayout",2).commit();ByteArrayOutputStream out=new ByteArrayOutputStream();LibraryBackup.write(db.getWritableDatabase(),out,c);File file=new File(c.getCacheDir(),"shortcuts.zip");Files.write(file.toPath(),out.toByteArray());org.json.JSONObject archive=LibraryBackup.inspect(c,Uri.fromFile(file));groups.delete(group);db.getWritableDatabase().delete("tag_usage",null,null);c.getSharedPreferences("display",0).edit().putInt("tagEditorCurrentLayout",0).putInt("tagEditorAllLayout",0).putInt("tagEditorGroupLayout",0).commit();LibraryBackup.restore(c,archive);assertEquals(1,groups.get(group).recentCount);assertEquals(2,groups.get(group).frequentCount);assertEquals(before,groups.shortcuts(group));assertEquals(3,scalar("SELECT use_count FROM tag_usage WHERE tag_id="+b));assertEquals(3,c.getSharedPreferences("display",0).getInt("tagEditorCurrentLayout",0));assertEquals(4,c.getSharedPreferences("display",0).getInt("tagEditorAllLayout",0));assertEquals(2,c.getSharedPreferences("display",0).getInt("tagEditorGroupLayout",0));
    }
    @Test public void upgradingTenPreservesFixedMembersAndDefaultsDynamicCountsToZero()throws Exception{
        long group=groups.create("旧组");groups.add(group,a);SQLiteDatabase sql=db.getWritableDatabase();sql.execSQL("DROP TABLE tag_group_items");sql.execSQL("DROP TABLE tag_usage");sql.execSQL("CREATE TABLE tag_groups_legacy(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL UNIQUE)");sql.execSQL("INSERT INTO tag_groups_legacy(id,name) SELECT id,name FROM tag_groups");sql.execSQL("DROP TABLE tag_groups");sql.execSQL("ALTER TABLE tag_groups_legacy RENAME TO tag_groups");sql.execSQL("CREATE TABLE tag_group_items(group_id INTEGER REFERENCES tag_groups(id) ON DELETE CASCADE,tag_id INTEGER REFERENCES tags(id) ON DELETE CASCADE,PRIMARY KEY(group_id,tag_id))");groups.add(group,a);sql.setVersion(10);db.close();java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);field.set(null,null);db=AppDatabase.get(c);groups=new TagGroups(db);assertEquals(AppDatabase.DB_VERSION,db.getWritableDatabase().getVersion());assertEquals(0,groups.get(group).recentCount);assertEquals(0,groups.get(group).frequentCount);assertEquals(Collections.singletonList(a),groups.shortcuts(group));try(Cursor q=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){assertFalse(q.moveToFirst());}
        File[] oldBackups=new File(c.getFilesDir(),"migration-backups").listFiles((dir,name)->name.startsWith("schema-10-"));assertNotNull(oldBackups);assertTrue(oldBackups.length>0);Arrays.sort(oldBackups,Comparator.comparing(File::getName));org.json.JSONObject oldArchive=LibraryBackup.inspect(c,Uri.fromFile(oldBackups[oldBackups.length-1]));groups.saveDefinition(group,"新定义",Collections.singleton(b),2,3);TagGroups.recordUse(db,b,123);LibraryBackup.restore(c,oldArchive);assertEquals("旧组",groups.get(group).name);assertEquals(0,groups.get(group).recentCount);assertEquals(0,groups.get(group).frequentCount);assertEquals(Collections.singletonList(a),groups.shortcuts(group));assertEquals(0,scalar("SELECT COUNT(*) FROM tag_usage"));
    }
    @Test public void deletingTagCascadesOnlyItsOwnUsage()throws Exception{
        TagGroups.recordUse(db,a,100);TagGroups.recordUse(db,b,200);TagGroups.recordUse(db,b,300);db.deleteTag(a);assertEquals(1,scalar("SELECT COUNT(*) FROM tag_usage"));assertEquals(2,scalar("SELECT use_count FROM tag_usage WHERE tag_id="+b));assertEquals(300,scalar("SELECT last_used FROM tag_usage WHERE tag_id="+b));db.deleteTag(b);assertEquals(0,scalar("SELECT COUNT(*) FROM tag_usage"));
    }
}
