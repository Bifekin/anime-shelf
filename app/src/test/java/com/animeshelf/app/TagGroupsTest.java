package com.animeshelf.app;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.net.Uri;
import java.io.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagGroupsTest {
    Context context;AppDatabase db;TagGroups groups;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();reset();context.deleteDatabase("anime_shelf.db");db=AppDatabase.get(context);db.getWritableDatabase();groups=new TagGroups(db);
    }
    void reset()throws Exception{
        java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);AppDatabase old=(AppDatabase)field.get(null);if(old!=null)old.close();field.set(null,null);
    }
    long media(String name){Models.MediaItem m=new Models.MediaItem();m.name=name;m.uri="content://test/"+name;return db.upsertMedia(m);}
    int scalar(String sql){try(Cursor q=db.getReadableDatabase().rawQuery(sql,null)){q.moveToFirst();return q.getInt(0);}}
    @Test @Config(qualifiers="w393dp-h852dp")
    public void editorWrapsAFewTagsAndCapsTheHeightForALargeGroup(){
        long id=groups.create("标签组");
        db.createTag("短标签");
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            android.app.Activity activity=host.get();
            Ui.prepare(activity);
            TagGroupEditor compact=new TagGroupEditor(activity,id,new TagGroupEditor.Data(db,id),result->{});
            int width=android.view.View.MeasureSpec.makeMeasureSpec(Ui.dp(activity,330),android.view.View.MeasureSpec.EXACTLY);
            int height=android.view.View.MeasureSpec.makeMeasureSpec(Ui.dp(activity,900),android.view.View.MeasureSpec.AT_MOST);
            compact.list.measure(width,height);
            int small=compact.list.getMeasuredHeight();
            assertTrue(small>0&&small<Ui.dp(activity,140));
            for(int n=0;n<80;n++)db.createTag("较长的图库标签 "+n);
            TagGroupEditor large=new TagGroupEditor(activity,id,new TagGroupEditor.Data(db,id),result->{});
            large.list.measure(width,height);
            assertTrue(large.list.getMeasuredHeight()>small);
            int limit=Math.max(88,Math.min(420,activity.getResources().getConfiguration().screenHeightDp-390));
            assertEquals(Ui.dp(activity,limit),large.list.getMeasuredHeight());
        }
    }

    private static android.app.AlertDialog latest(){
        return org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    }
    @Test public void createSecondGroupKeepsSelectionButDoesNotSaveBeforeApply()throws Exception{
        long a=groups.create("A"),tag=db.createTag("雪");
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var activity=host.get();Ui.prepare(activity);
            TagGroupUi.batchMembership(activity,List.of(tag),true,()->{});
            TagDraftTest.drain();
            var pick=latest();android.widget.ListView list=pick.findViewById(android.R.id.list);
            list.performItemClick(list.getAdapter().getView(0,null,list),0,a);
            pick.getButton(-3).performClick();
            var input=latest();
            var field=new AlbumSelectionTest().input(input.getWindow().getDecorView());
            field.setText("B");input.getButton(-1).performClick();TagDraftTest.drain();
            long b=groups.create("B");
            assertTrue(groups.forTag(tag).isEmpty());
            assertTrue(pick.isShowing());
            pick.getButton(-1).performClick();TagDraftTest.drain();
            assertEquals(Set.of(a,b),groups.forTag(tag));
        }
    }
    @Test public void fixedEditorPreservesOtherClientsAndDetectsConcurrentRemoval()throws Exception{
        long a=db.createTag("A"),b=db.createTag("B"),x=db.createTag("X");
        long g=groups.saveDefinition(0,"角色",List.of(a),0,0);
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var activity=host.get();Ui.prepare(activity);
            var first=new TagGroupEditor(activity,g,new TagGroupEditor.Data(db,g),id->{});
            first.show();first.toggleChip(b);
            groups.add(g,x);
            first.commit();TagDraftTest.drain();
            assertEquals(Set.of(g),groups.forTag(x));assertEquals(Set.of(g),groups.forTag(b));
            var second=new TagGroupEditor(activity,g,new TagGroupEditor.Data(db,g),id->{});
            second.show();second.toggleChip(a);second.toggleChip(b);
            groups.changeMemberships(List.of(a),List.of(g),false);
            second.commit();TagDraftTest.drain();
            assertTrue(second.dialog.isShowing());assertNotNull(second.name.getError());
            assertEquals(Set.of(g),groups.forTag(b));assertEquals(Set.of(g),groups.forTag(x));
            assertTrue(groups.forTag(a).isEmpty());
            second.dialog.dismiss();
        }
    }
    @Test public void deletedReferencesDifferFromAnEmptyGroupAndSameNameRecreation()throws Exception{
        media("sample.jpg");
        long group=groups.create("作品");
        SmartRule include=new SmartRule();
        include.conditions.add(new SmartRule.Condition("tagGroup","eq",""+group));
        long positive=db.createAlbum("有作品",null,true,include.toJson());
        SmartRule.Group excluded=new SmartRule.Group();excluded.not=true;excluded.conditions.addAll(include.conditions);
        SmartRule negative=new SmartRule();negative.groups.add(excluded);
        long without=db.createAlbum("不含作品",null,true,negative.toJson());
        SmartRule ref=new SmartRule();ref.conditions.add(new SmartRule.Condition("albumRef","eq",""+without));
        long nested=db.createAlbum("嵌套",null,true,ref.toJson());
        assertEquals("0",db.getAlbum(positive).countLabel());
        assertEquals("1",db.getAlbum(without).countLabel());
        assertEquals("1",db.getAlbum(nested).countLabel());
        assertEquals(3,AlbumReferences.affected(AlbumRules.definitions(db),Set.of(group),true,false));
        assertEquals(1,AlbumReferences.affected(AlbumRules.definitions(db),Set.of(without),false,false));
        groups.delete(group);
        assertNotEquals(group,groups.create("作品"));
        for(long id:List.of(positive,without,nested))assertEquals("条件失效",db.getAlbum(id).countLabel());
    }
    @Test public void currentRealGroupOnlyAndNoLeftoverTagWhenRemoved(){
        long id=groups.create("角色");
        long member=TagManagementActivity.createTagInGroup(db,"角色A",id);
        assertEquals(Set.of(id),groups.forTag(member));
        for(long virtual:List.of(TagGroups.ALL,TagGroups.UNGROUPED))
            assertTrue(groups.forTag(TagManagementActivity.createTagInGroup(db,"其他"+virtual,virtual)).isEmpty());
        groups.delete(id);
        try{TagManagementActivity.createTagInGroup(db,"失效",id);fail();}catch(IllegalArgumentException expected){}
        assertEquals(0,scalar("SELECT count(*) FROM tags WHERE name='失效'"));
    }
    @Test public void aTagCanBelongToMultipleGroupsAndDeletingGroupKeepsAnnotations()throws Exception{
        long character=db.createTag("初音未来"),plain=db.createTag("未分类"),a=groups.create("角色"),b=groups.create("歌姬"),photo=media("one.png");
        db.addTagToMedia(photo,character,"MANUAL",1);db.setRating(photo,4);groups.setForTag(character,Arrays.asList(a,b));
        assertEquals(new HashSet<>(Arrays.asList(a,b)),groups.forTag(character));assertEquals(character,groups.tags(a,"",0).get(0).id);assertEquals(plain,groups.tags(TagGroups.UNGROUPED,"",0).get(0).id);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED',baseline_hash='unchanged' WHERE media_id=?",new Object[]{photo});
        groups.delete(a);assertEquals(Collections.singleton(b),groups.forTag(character));assertEquals(1,db.getTagsForMedia(photo).size());assertEquals(4,db.getMedia(photo).rating);
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT status,baseline_hash FROM sidecar_jobs WHERE media_id=?",new String[]{""+photo})){assertTrue(q.moveToFirst());assertEquals("SAVED",q.getString(0));assertEquals("unchanged",q.getString(1));}
        groups.setForTag(character,Collections.emptyList());assertEquals(2,groups.tags(TagGroups.UNGROUPED,"",0).size());
    }
    @Test public void groupFilterMatchesAnyMemberWithoutDuplicateImagesAndAliasSearchIsScoped()throws Exception{
        long a=db.createTag("角色甲"),b=db.createTag("角色乙"),c=db.createTag("角色丙"),group=groups.create("作品");groups.setMembers(group,Arrays.asList(a,b));
        SearchNameFixture.put(context,a,"character_a");long both=media("both.png"),other=media("other.png");db.addTagToMedia(both,a,"MANUAL",1);db.addTagToMedia(both,b,"MANUAL",1);db.addTagToMedia(other,c,"MANUAL",1);
        LibraryQuery q=new LibraryQuery();q.mode="tagGroup";q.id=group;assertEquals(Collections.singletonList(both),q.ids(db));assertEquals(1,q.count(db));assertEquals(1,q.page(db,0,240).size());
        assertEquals(a,groups.tags(group,"character_a",200).get(0).id);assertTrue(groups.tags(TagGroups.UNGROUPED,"character_a",200).isEmpty());
        groups.setMembers(group,Collections.singletonList(c));assertEquals(Collections.singletonList(other),q.ids(db));assertEquals(2,db.getTagsForMedia(both).size());
    }
    @Test public void upgradeFiveFlattensHierarchyAndPreservesGroupsRulesAndTagIds()throws Exception{
        long root=db.createTag("作品"),branch=db.createTag("原神"),leaf=db.createTag("刻晴"),existing=groups.create("作品");groups.add(existing,root);
        db.getWritableDatabase().execSQL("UPDATE tags SET parent_id=? WHERE id=?",new Object[]{root,branch});db.getWritableDatabase().execSQL("UPDATE tags SET parent_id=? WHERE id=?",new Object[]{branch,leaf});
        long photo=media("legacy.png");db.addTagToMedia(photo,leaf,"MANUAL",1);SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("tagId","eq",""+leaf));long album=db.createAlbum("角色图库",null,true,rule.toJson());
        db.getWritableDatabase().setVersion(5);reset();db=AppDatabase.get(context);groups=new TagGroups(db);
        assertEquals(AppDatabase.DB_VERSION,db.getReadableDatabase().getVersion());assertEquals(0,scalar("SELECT COUNT(*) FROM tags WHERE parent_id IS NOT NULL"));assertEquals(leaf,db.getTagsForMedia(photo).get(0).id);assertEquals(1,db.getAlbum(album).count);
        assertEquals(Collections.singleton(root),new HashSet<>(Collections.singletonList(groups.tags(existing,"",0).get(0).id)));
        Map<String,TagGroups.Group> names=new HashMap<>();for(TagGroups.Group g:groups.groups())names.put(g.name,g);
        assertTrue(names.containsKey("作品（旧层级）"));assertEquals(2,names.get("作品（旧层级）").count);assertEquals(leaf,groups.tags(names.get("作品 / 原神").id,"",0).get(0).id);
        int count=groups.groups().size();TagGroups.migrateLegacy(db.getWritableDatabase());assertEquals(count,groups.groups().size());
        File[] backup=new File(context.getFilesDir(),"migration-backups").listFiles((d,n)->n.startsWith("schema-5-"));assertNotNull(backup);assertTrue(backup.length>0);
    }
    @Test public void backupsRestoreGroupsAndKeepTheirColor()throws Exception{
        long tag=db.createTag("初音"),group=groups.create("收藏标签");
        groups.add(group,tag);
        File backup=new File(context.getFilesDir(),"groups.zip");

        db.getWritableDatabase().execSQL("UPDATE tags SET color=NULL WHERE id=?",new Object[]{tag});
        db.getWritableDatabase().setVersion(14);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        LibraryBackup.write(db.getReadableDatabase(),bytes);
        java.nio.file.Files.write(backup.toPath(),bytes.toByteArray());
        db.getWritableDatabase().setVersion(AppDatabase.DB_VERSION);
        LibraryBackup.restore(context,LibraryBackup.inspect(context,Uri.fromFile(backup)));
        assertEquals(Collections.singleton(group),groups.forTag(tag));
        assertNotEquals(0,db.getTag(tag).color);

        int accent=0xff35ac8c;
        assertTrue(TagColors.save(db,tag,accent));
        bytes.reset();
        LibraryBackup.write(db.getReadableDatabase(),bytes);
        java.nio.file.Files.write(backup.toPath(),bytes.toByteArray());
        groups.delete(group);
        LibraryBackup.restore(context,LibraryBackup.inspect(context,Uri.fromFile(backup)));
        assertEquals(Collections.singleton(group),groups.forTag(tag));
        assertEquals(accent,db.getTag(tag).color);
    }
    @Test public void legacyColorsMigrateOnlyWhenColoredGroupsAgree(){
        long single=db.createTag("一致"),mixed=db.createTag("不同"),explicit=db.createTag("已有颜色");
        long a=groups.create("甲"),b=groups.create("乙");
        groups.add(a,single);groups.add(a,mixed);groups.add(b,mixed);groups.add(a,explicit);
        int red=0xffbc2245,blue=0xff346abc,green=0xff368e40;
        db.getWritableDatabase().execSQL("UPDATE tags SET color=NULL WHERE id IN (?,?)",new Object[]{single,mixed});
        db.getWritableDatabase().execSQL("UPDATE tag_groups SET chip_color=? WHERE id=?",new Object[]{red,a});
        db.getWritableDatabase().execSQL("UPDATE tag_groups SET chip_color=? WHERE id=?",new Object[]{blue,b});
        assertTrue(TagColors.save(db,explicit,green));
        TagColors.migrateGroups(db.getWritableDatabase());
        assertEquals(red,db.getTag(single).color);
        assertEquals(0,db.getTag(mixed).color);
        assertEquals(green,db.getTag(explicit).color);
        assertEquals(0,scalar("SELECT COUNT(*) FROM tag_groups WHERE chip_color<>0"));
    }
    @Test public void upgradeSixteenAssignsMissingColorsOnceAndPreservesCustomColors()throws Exception{
        long existing=db.createTag("已有配色"),missing=db.createTag("没有配色"),invalid=db.createTag("旧颜色无效");
        long image=media("colored.png");
        db.addTagToMedia(image,missing,"MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?",new Object[]{image});
        assertTrue(TagColors.save(db,existing,0xff843fc1));
        db.getWritableDatabase().execSQL("UPDATE tags SET color=NULL WHERE id=?",new Object[]{missing});
        db.getWritableDatabase().execSQL("UPDATE tags SET color='invalid' WHERE id=?",new Object[]{invalid});
        db.getWritableDatabase().setVersion(16);
        reset();db=AppDatabase.get(context);
        int generated=db.getTag(missing).color;
        assertNotEquals(0,generated);
        assertNotEquals(0,db.getTag(invalid).color);
        assertEquals(0xff843fc1,db.getTag(existing).color);
        assertEquals(generated,db.getTagsForMedia(image).get(0).color);
        assertEquals(1,scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='SAVED'"));
        reset();db=AppDatabase.get(context);
        assertEquals(generated,db.getTag(missing).color);
        long imported=db.createMetadataTag("外部标签");
        int importedColor=db.getTag(imported).color;
        assertNotEquals(0,importedColor);
        assertEquals(imported,db.createMetadataTag("外部标签"));
        assertEquals(importedColor,db.getTag(imported).color);
    }
    @Test public void renamingTagsKeepsGroupsAndRejectsDuplicateGroupNames()throws Exception{
        long from=db.createTag("旧角色"),to=db.createTag("新角色"),a=groups.create("角色"),b=groups.create("作品");groups.setForTag(from,Arrays.asList(a,b));groups.add(a,to);
        assertTrue(db.renameTag(from,"重命名角色"));assertEquals(new HashSet<>(Arrays.asList(a,b)),groups.forTag(from));assertEquals(Collections.singleton(a),groups.forTag(to));assertEquals(2,scalar("SELECT COUNT(*) FROM tags"));assertEquals(0,scalar("SELECT COUNT(*) FROM tags WHERE parent_id IS NOT NULL"));
        try{groups.saveDefinition(b,"角色",Collections.singleton(to),0,0);fail();}catch(IllegalArgumentException expected){}assertEquals(b,groups.saveDefinition(b,"新作品",Collections.singleton(to),0,0));
    }
    @After public void close(){if(db!=null)db.close();}
}
