package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import java.io.File;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagManagementDataTest {
    LibraryDatabaseTest fixture;AppDatabase db;Context c;SidecarManager sidecar;
    @Before public void setup()throws Exception{fixture=new LibraryDatabaseTest();fixture.setup();db=fixture.db;c=fixture.context;sidecar=new SidecarManager(c,db);}
    Set<String> tags(long id){Set<String> names=new HashSet<>();for(Models.Tag tag:db.getTagsForMedia(id))names.add(tag.name);return names;}
    byte[] xml(String stem)throws Exception{return Files.readAllBytes(new File(fixture.directory,stem+".xmp").toPath());}
    @Test public void renameMarksAllAffectedImagesPendingAndLeavesFilesUntouched()throws Exception{
        Models.MediaItem a=fixture.media("a.png"),b=fixture.media("b.png"),other=fixture.media("other.png");long tag=db.addTagToMedia(a.id,"原标签","MANUAL",1);db.addTagToMedia(b.id,tag,"MANUAL",1);db.addTagToMedia(other.id,"别的标签","MANUAL",1);
        for(Models.MediaItem m:Arrays.asList(a,b,other))assertTrue(sidecar.exportById(m.id));byte[] before=xml("a"),image=Files.readAllBytes(new File(a.path).toPath());long mtime=new File(a.path).lastModified();
        long group=new TagGroups(db).create("组");new TagGroups(db).add(group,tag);assertTrue(db.renameTag(tag,"新标签"));assertEquals("PENDING",fixture.state(a.id));assertEquals("PENDING",fixture.state(b.id));assertEquals("SAVED",fixture.state(other.id));assertEquals(Collections.singleton("新标签"),tags(a.id));assertEquals(Collections.singleton(group),new TagGroups(db).forTag(tag));assertArrayEquals(before,xml("a"));assertArrayEquals(image,Files.readAllBytes(new File(a.path).toPath()));assertEquals(mtime,new File(a.path).lastModified());
    }
    @Test public void explicitlyReadingOldXmlRestoresItsLiteralNameDespiteRenameAlias()throws Exception{
        Models.MediaItem a=fixture.media("read.png"),b=fixture.media("second.png");long old=db.addTagToMedia(a.id,"原标签","MANUAL",1);db.addTagToMedia(b.id,old,"MANUAL",1);assertTrue(sidecar.exportById(a.id));assertTrue(sidecar.exportById(b.id));assertTrue(db.renameTag(old,"新标签"));assertEquals(old,new LibraryOps(c).resolveTag("原标签"));
        byte[] before=xml("read");assertTrue(sidecar.importSidecar(a,true));assertEquals(Collections.singleton("原标签"),tags(a.id));assertEquals(Collections.singleton("新标签"),tags(b.id));assertEquals("SAVED",fixture.state(a.id));assertEquals("PENDING",fixture.state(b.id));long recreated=db.getTagsForMedia(a.id).get(0).id;assertNotEquals(old,recreated);assertEquals(recreated,new LibraryOps(c).resolveTag("原标签"));assertEquals(old,new LibraryOps(c).resolveTag("新标签"));assertArrayEquals(before,xml("read"));
        try(Cursor check=db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){assertFalse(check.moveToFirst());}
    }
    @Test public void savingRenameThenDeleteActuallyRemovesOldNamesFromXml()throws Exception{
        Models.MediaItem a=fixture.media("write.png");long id=db.addTagToMedia(a.id,"原标签","MANUAL",1);db.addTagToMedia(a.id,"保留标签","MANUAL",1);assertTrue(sidecar.exportById(a.id));assertTrue(db.renameTag(id,"新标签"));assertTrue(sidecar.exportById(a.id));assertEquals(new HashSet<>(Arrays.asList("新标签","保留标签")),new HashSet<>(XmpCodec.read(xml("write")).tags));db.deleteTag(id);assertEquals("PENDING",fixture.state(a.id));assertTrue(sidecar.exportById(a.id));assertEquals(Collections.singleton("保留标签"),new HashSet<>(XmpCodec.read(xml("write")).tags));assertTrue(sidecar.importSidecar(a,true));assertEquals(Collections.singleton("保留标签"),tags(a.id));
    }
    @Test public void deletingTagClearsDependenciesAndReadingUnchangedXmlRecreatesIt()throws Exception{
        Models.MediaItem a=fixture.media("delete.png"),b=fixture.media("delete2.png");long tag=db.addTagToMedia(a.id,"待删","MANUAL",1);db.addTagToMedia(b.id,tag,"MANUAL",1);long group=new TagGroups(db).create("组");new TagGroups(db).add(group,tag);new LibraryOps(c).alias(tag,"别名");assertTrue(sidecar.exportById(a.id));assertTrue(sidecar.exportById(b.id));byte[] before=xml("delete");db.deleteTag(tag);
        assertNull(db.getTag(tag));assertTrue(tags(a.id).isEmpty());assertTrue(tags(b.id).isEmpty());assertTrue(new TagGroups(db).forTag(tag).isEmpty());assertEquals(0,fixture.scalar("SELECT COUNT(*) FROM tag_aliases"));assertEquals("PENDING",fixture.state(a.id));assertEquals("PENDING",fixture.state(b.id));assertArrayEquals(before,xml("delete"));assertTrue(sidecar.importSidecar(a,true));assertEquals(Collections.singleton("待删"),tags(a.id));assertTrue(tags(b.id).isEmpty());assertEquals("SAVED",fixture.state(a.id));assertEquals("PENDING",fixture.state(b.id));
    }
    @Test public void renameRejectsCanonicalAndAliasConflictsAtomically()throws Exception{
        Models.MediaItem a=fixture.media("conflict.png");long tag=db.addTagToMedia(a.id,"甲","MANUAL",1),other=db.createTag("乙");new LibraryOps(c).alias(other,"乙的别名");assertTrue(sidecar.exportById(a.id));assertFalse(db.renameTag(tag,"乙"));assertFalse(db.renameTag(tag,"乙的别名"));assertFalse(db.renameTag(tag," "));assertEquals("甲",db.getTag(tag).name);assertEquals("SAVED",fixture.state(a.id));
    }
    @Test public void editingGroupMembersPreservesOtherGroupsAndNeverChangesImageMetadata()throws Exception{
        Models.MediaItem image=fixture.media("group-edit.png");long a=db.addTagToMedia(image.id,"甲","MANUAL",1),b=db.createTag("乙"),added=db.createTag("丙");assertTrue(sidecar.exportById(image.id));TagGroups groups=new TagGroups(db);long edited=groups.saveDefinition(0,"原组",Arrays.asList(a,b),2,3),other=groups.create("其他组");groups.add(other,a);byte[] before=xml("group-edit"),imageBefore=Files.readAllBytes(new File(image.path).toPath());long mtime=new File(image.path).lastModified();
        assertEquals(edited,groups.saveDefinition(edited,"新组",Arrays.asList(b,added),4,5));assertEquals(Collections.singleton(other),groups.forTag(a));assertEquals(Collections.singleton(edited),groups.forTag(b));assertEquals(Collections.singleton(edited),groups.forTag(added));assertEquals("新组",groups.get(edited).name);assertEquals(4,groups.get(edited).recentCount);assertEquals(5,groups.get(edited).frequentCount);assertEquals(Collections.singleton("甲"),tags(image.id));assertEquals("SAVED",fixture.state(image.id));assertArrayEquals(before,xml("group-edit"));assertArrayEquals(imageBefore,Files.readAllBytes(new File(image.path).toPath()));assertEquals(mtime,new File(image.path).lastModified());
    }
    @Test public void invalidGroupEditRollsBackNameOptionsAndEveryMembership()throws Exception{
        long a=db.createTag("甲"),b=db.createTag("乙");TagGroups groups=new TagGroups(db);long edited=groups.saveDefinition(0,"原组",Collections.singleton(a),2,3),other=groups.create("其他");groups.add(other,a);
        try{groups.saveDefinition(edited,"新名称",Arrays.asList(b,999999L),5,6);fail();}catch(IllegalArgumentException expected){}assertEquals(new HashSet<>(Arrays.asList(edited,other)),groups.forTag(a));assertTrue(groups.forTag(b).isEmpty());assertEquals("原组",groups.get(edited).name);assertEquals(2,groups.get(edited).recentCount);assertEquals(3,groups.get(edited).frequentCount);
        try{groups.saveDefinition(edited,"其他",Collections.singleton(b),0,0);fail();}catch(IllegalArgumentException expected){}assertEquals(new HashSet<>(Arrays.asList(edited,other)),groups.forTag(a));assertTrue(groups.forTag(b).isEmpty());assertEquals("原组",groups.get(edited).name);
    }
    @Test public void unusedTagCountsAndGroupChangesNeverMarkImagesDirty()throws Exception{
        Models.MediaItem a=fixture.media("group.png");long used=db.addTagToMedia(a.id,"使用中","MANUAL",1),unused=db.createTag("空标签");assertTrue(sidecar.exportById(a.id));TagGroups groups=new TagGroups(db);long group=groups.create("作品");groups.add(group,used);groups.add(group,unused);assertEquals(group,groups.saveDefinition(group,"新作品",Arrays.asList(used,unused),0,0));groups.delete(group);Map<Long,Integer> counts=new HashMap<>();for(Models.Tag tag:groups.tags(TagGroups.ALL,"",0))counts.put(tag.id,tag.count);assertEquals(Integer.valueOf(1),counts.get(used));assertEquals(Integer.valueOf(0),counts.get(unused));assertEquals("SAVED",fixture.state(a.id));assertNotNull(db.getTag(used));
    }
}
