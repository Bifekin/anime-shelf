package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagDraftTest {
    Context context;AppDatabase db;long first,second,all,some,unrelated;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();java.lang.reflect.Field field=AppDatabase.class.getDeclaredField("INSTANCE");field.setAccessible(true);AppDatabase old=(AppDatabase)field.get(null);if(old!=null)old.close();field.set(null,null);context.deleteDatabase("anime_shelf.db");db=AppDatabase.get(context);
        first=media("first.png");second=media("second.png");all=db.createTag("作品");some=db.createTag("角色");unrelated=db.createTag("未选");db.addTagToMedia(first,all,"MANUAL",1);db.addTagToMedia(second,all,"MANUAL",1);db.addTagToMedia(first,some,"MANUAL",1);db.setRating(first,4);db.setFavorite(first,true);
    }
    long media(String name){Models.MediaItem item=new Models.MediaItem();item.name=name;item.uri="content://test-tag-draft/"+name;ThumbnailInputs.register(context,item.uri);item.relativePath="Test/";return db.upsertMedia(item);}
    TagDraft draft(){return TagDraft.load(db,Arrays.asList(first,second,first));}
    int scalar(String sql){try(Cursor q=db.getReadableDatabase().rawQuery(sql,null)){q.moveToFirst();return q.getInt(0);}}
    Set<Long> tags(long image){Set<Long> result=new HashSet<>();for(Models.Tag tag:db.getTagsForMedia(image))result.add(tag.id);return result;}
    @Test public void mixedCycleRestoresTheSamePhotosWhenOtherChangesAreSaved()throws Exception{
        long third=media("third.png"),fourth=media("fourth.png");
        db.addTagToMedia(third,some,"MANUAL",1);
        List<Long> selection=Arrays.asList(first,second,third,fourth,first);
        TagDraft d=TagDraft.load(db,selection);
        assertEquals(4,d.media.size());
        assertEquals(TagDraft.SOME,d.state(some));
        d.toggle(some,false);
        assertEquals(TagDraft.ALL,d.state(some));
        assertFalse(new TagChipAdapter.Chip(d,some).draftOutline);
        d.toggle(some,false);
        assertEquals(TagDraft.NONE,d.state(some));
        assertFalse(new TagChipAdapter.Chip(d,some).draftOutline);

        TagDraft restored=TagDraft.load(db,selection);
        restored.restore(d.json());
        assertEquals(TagDraft.NONE,restored.state(some));
        restored.toggle(some,false);
        assertEquals(TagDraft.SOME,restored.state(some));
        assertFalse(restored.dirty());
        restored.toggle(unrelated,false);
        assertEquals(4,restored.commit(context,null));
        for(long image:restored.media){
            assertTrue(tags(image).contains(unrelated));
            assertEquals("Original membership for "+image,image==first||image==third,tags(image).contains(some));
        }
    }
    @Test public void cancellingAddedTagsKeepsThemCurrentAcrossRestorationWithoutSavingAnything()throws Exception{
        TagDraft outlines=draft();
        assertFalse(new TagChipAdapter.Chip(outlines,unrelated).draftOutline);
        outlines.toggle(unrelated,false);
        assertTrue(new TagChipAdapter.Chip(outlines,unrelated).draftOutline);
        outlines.toggle(unrelated,false);
        assertTrue(new TagChipAdapter.Chip(outlines,unrelated).draftOutline);
        TagDraft d=draft();assertFalse(d.current(unrelated));d.toggle(unrelated,false);assertTrue(d.current(unrelated));assertEquals(TagDraft.ALL,d.state(unrelated));assertFalse(new TagChipAdapter.Chip(d,unrelated).cancelledAddition);d.toggle(unrelated,false);assertEquals(TagDraft.NONE,d.state(unrelated));assertTrue(d.current(unrelated));assertFalse(d.dirty());
        long created=d.add("新增后取消");d.toggle(created,false);assertTrue(d.current(created));assertFalse(d.dirty());TagDraft restored=draft();restored.restore(d.json());assertTrue(restored.current(unrelated));assertTrue(restored.current(created));assertEquals(TagDraft.NONE,restored.state(created));assertTrue(new TagChipAdapter.Chip(restored,created).cancelledAddition);assertEquals(0,restored.commit(context,null));assertEquals(3,scalar("SELECT COUNT(*) FROM tags"));assertEquals(0,scalar("SELECT COUNT(*) FROM edit_history"));restored.toggle(created,false);assertEquals(TagDraft.ALL,restored.state(created));
    }
    @Test public void fullySelectedTagsCanBeRemovedAndRestored(){
        TagDraft d=draft();assertEquals(TagDraft.ALL,d.state(all));d.toggle(all,false);assertEquals(TagDraft.NONE,d.state(all));assertFalse(new TagChipAdapter.Chip(d,all).cancelledAddition);assertTrue(d.current(all));d.toggle(all,false);assertEquals(TagDraft.ALL,d.state(all));assertFalse(d.dirty());
    }
    @Test public void newTagsAndAliasesAreDraftOnlyUntilSaveAndSurviveRecreation()throws Exception{
        SearchNameFixture.put(context,some,"character");TagDraft d=draft();assertEquals(some,d.add("character"));long created=d.add("新草稿");assertTrue(created<0);assertEquals(3,scalar("SELECT COUNT(*) FROM tags"));assertEquals(Collections.singletonList(some),d.candidates(TagGroups.ALL,"character"));
        TagDraft restored=draft();restored.restore(d.json());assertEquals(d.changes,restored.changes);assertEquals("新草稿",restored.tags.get(created).name);assertEquals(TagDraft.ALL,restored.state(created));assertEquals(3,scalar("SELECT COUNT(*) FROM tags"));assertFalse(tags(second).contains(some));
    }
    @Test public void savingOnlyChangesChosenTagsAndPreservesUnrelatedState()throws Exception{
        TagDraft d=draft();d.toggle(some,false);d.add("新草稿");db.addTagToMedia(second,unrelated,"MANUAL",1);assertEquals(2,d.commit(context,null));
        assertTrue(tags(second).containsAll(Arrays.asList(all,some,unrelated)));assertEquals(4,db.getMedia(first).rating);assertTrue(db.getMedia(first).favorite);assertEquals(0,scalar("SELECT COUNT(*) FROM edit_history"));assertEquals(2,scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE status='PENDING'"));
    }
    @Test public void draftColorSurvivesRecreationAndIsSavedForNewTagsOnly()throws Exception{
        TagDraft d=draft();
        long fresh=d.add("新颜色标签");
        int color=d.tags.get(fresh).color;
        assertNotEquals(0,color);
        d.add("其他入口也创建的标签");
        long existing=db.createTag("其他入口也创建的标签",0xff37639c);
        TagDraft restored=draft();restored.restore(d.json());
        assertEquals(color,restored.tags.get(fresh).color);
        restored.commit(context,null);
        assertEquals(color,db.getTag(db.createTag("新颜色标签")).color);
        assertEquals(0xff37639c,db.getTag(existing).color);
    }
    @Test public void cancellationAndStaleSelectionRollBackNewTagsAndAllAnnotations()throws Exception{
        TagDraft d=draft();d.add("不能残留");d.set(unrelated,TagDraft.ADD);db.deleteTag(unrelated);
        try{d.commit(context,null);fail("Deleted tags must abort the complete save");}catch(IllegalArgumentException expected){}assertEquals(0,scalar("SELECT COUNT(*) FROM tags WHERE name='不能残留'"));assertEquals(0,scalar("SELECT COUNT(*) FROM edit_history"));assertFalse(tags(second).contains(some));
        TagDraft cancel=draft();cancel.add("取消草稿");TaskUi.Progress p=new TaskUi.Progress(null,null);p.cancelled=true;try{cancel.commit(context,p);fail("Cancelled save must not commit");}catch(Exception expected){}assertEquals(0,scalar("SELECT COUNT(*) FROM tags WHERE name='取消草稿'"));assertTrue(cancel.dirty());
        TagDraft deleted=draft();deleted.add("已删除图片不应修改");db.getWritableDatabase().execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{second});try{deleted.commit(context,null);fail("Trashed images must reject the complete save");}catch(IllegalArgumentException expected){}assertEquals(0,scalar("SELECT COUNT(*) FROM tags WHERE name='已删除图片不应修改'"));
    }
    @Test public void candidatesHaveNoTwoHundredLimitAndCanFilterByAliasAndGroups(){
        TagGroups groups=new TagGroups(db);long group=groups.create("角色组");groups.add(group,some);SearchNameFixture.put(context,some,"character");db.getWritableDatabase().beginTransaction();try{for(int i=0;i<320;i++)db.createTag("候选"+i);db.getWritableDatabase().setTransactionSuccessful();}finally{db.getWritableDatabase().endTransaction();}
        TagDraft d=draft();assertEquals(323,d.candidates(TagGroups.ALL,"").size());assertEquals(320,d.candidates(TagGroups.ALL,"候选").size());assertEquals(Collections.singletonList(some),d.candidates(group,"character"));assertFalse(d.candidates(TagGroups.UNGROUPED,"").contains(some));
    }
    @Test public void removeModeNeverAddsLabelsAndLeavesOtherImagesAlone()throws Exception{
        TagDraft d=draft();d.toggle(unrelated,true);assertFalse(d.dirty());d.toggle(some,true);assertEquals(TagDraft.NONE,d.state(some));d.commit(context,null);assertFalse(tags(first).contains(some));assertEquals(Collections.singleton(all),tags(second));assertEquals(0,scalar("SELECT COUNT(*) FROM media_tags WHERE tag_id="+unrelated));
    }
    static void drain(){for(int i=0;i<3;i++)ActivitySmokeTest.drain();}
    Intent intent(){return new Intent(context,TagEditorActivity.class).putExtra("selection",SelectionStore.save(context,Arrays.asList(first,second)));}
    @Test public void editorKeepsSelectionAndDraftAcrossSearchAndRecreationWithoutAssigningMedia()throws Exception{
        Bundle saved=new Bundle();
        try(ActivityController<TagEditorActivity> editor=Robolectric.buildActivity(TagEditorActivity.class,intent()).setup()){
            drain();TagEditorActivity a=editor.get();assertEquals(2,a.previewAdapter.getItemCount());assertFalse(a.save.isEnabled());a.draft.toggle(some,false);a.stage("新草稿");drain();a.search.setText("作品");a.rebuild();drain();assertTrue(a.draft.dirty());assertTrue(a.save.isEnabled());assertTrue(a.adapter.getCount()>0);editor.saveInstanceState(saved);
        }
        try(ActivityController<TagEditorActivity> editor=Robolectric.buildActivity(TagEditorActivity.class,intent()).create(saved).start().resume().visible()){
            drain();TagEditorActivity a=editor.get();assertEquals("作品",a.search.getText().toString());assertEquals(TagDraft.ALL,a.draft.state(some));assertTrue("Draft names must survive recreation",a.draft.names.containsKey("新草稿"));assertEquals(4,scalar("SELECT COUNT(*) FROM tags"));a.onBackPressed();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"放弃本次标签更改？"));dialog.getButton(-1).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();assertTrue("Discard must finish the editor",a.isFinishing());assertFalse(tags(second).contains(some));
        }
    }
    @Test public void chipRowsWrapRecycleAndKeepTriStateAndLargeLabelsAccessible(){
        TagDraft d=draft();List<TagChipAdapter.Chip> chips=new ArrayList<>();for(long id:d.tags.keySet())chips.add(new TagChipAdapter.Chip(d,id));android.graphics.Paint paint=new android.graphics.Paint();paint.setTextSize(20);List<TagChipAdapter.Row> rows=new ArrayList<>();TagChipAdapter.section(rows,"当前",chips,100,paint,32,6);assertTrue("Narrow rows must wrap",rows.size()>2);
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            final long[] selected={0};TagChipAdapter adapter=new TagChipAdapter(host.get(),id->selected[0]=id);adapter.items(rows);ListView parent=new ListView(host.get());View recycled=null;
            for(int i=1;i<rows.size();i++){recycled=adapter.getView(i,recycled,parent);TagChipAdapter.Holder holder=(TagChipAdapter.Holder)recycled.getTag();int visible=0;for(TextView view:holder.chips)if(view.getVisibility()==View.VISIBLE)visible++;assertEquals(rows.get(i).chips.size(),visible);TextView chip=holder.chips.get(0);chip.performClick();assertEquals(rows.get(i).chips.get(0).id,selected[0]);assertTrue(chip.getContentDescription().toString().contains(" / 2"));}
        }
    }
    @Test public void viewerTagButtonOpensTheEditorDirectly(){
        Intent view=new Intent(context,ViewerActivity.class).putExtra("ids",new long[]{first,second});
        try(ActivityController<ViewerActivity> viewer=Robolectric.buildActivity(ViewerActivity.class,view).setup()){
            viewer.get().findViewById(R.id.btnTag).performClick();Intent started=Shadows.shadowOf(viewer.get()).getNextStartedActivity();assertEquals(TagEditorActivity.class.getName(),started.getComponent().getClassName());assertNotNull(started.getStringExtra("selection"));
        }
    }
    @Test public void thumbnailStripLoadsAllSelectedMediaOpensViewerOnClickAndGalleryOnLongPress(){
        List<Long> many=new ArrayList<>();
        many.add(first);many.add(second);
        for(int i=0;i<8;i++){
            Models.MediaItem m=new Models.MediaItem();
            m.uri="content://media/external/images/media/"+(200+i);
            ThumbnailInputs.register(context,m.uri);
            m.name="batch-"+i+".jpg";
            m.relativePath="Pictures/Batch/";
            m.mime="image/jpeg";
            m.volume="primary";
            m.dateModified=1700000100000L+i*1000L;
            many.add(db.upsertMedia(m));
        }
        Intent open=new Intent(context,TagEditorActivity.class)
                .putExtra("selection",SelectionStore.save(context,many));
        try(ActivityController<TagEditorActivity> editor=Robolectric.buildActivity(TagEditorActivity.class,open).setup()){
            drain();
            TagEditorActivity a=editor.get();
            assertEquals("Strip must show all selected pending images without 8-item cap",10,a.previewAdapter.getItemCount());

            TagEditorActivity.PreviewHolder holder=a.previewAdapter.onCreateViewHolder(a.strip,0);
            a.previewAdapter.onBindViewHolder(holder,3);
            assertTrue(holder.image.performClick());
            Intent viewerIntent=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(viewerIntent);
            assertEquals(ViewerActivity.class.getName(),viewerIntent.getComponent().getClassName());
            assertEquals(many.get(3).longValue(),viewerIntent.getLongExtra("selectedId",0));
            assertEquals(3,viewerIntent.getIntExtra("index",-1));

            assertTrue(holder.image.performLongClick());
            drain();
            Intent galleryIntent=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(galleryIntent);
            assertEquals(GalleryActivity.class.getName(),galleryIntent.getComponent().getClassName());
            LibraryQuery q=LibraryQuery.parse(galleryIntent.getStringExtra("query"));
            assertEquals(10,q.ids(db).size());
        }
    }
    @Test public void offlineItemsStayInTheDraftButNotThePreviewGallery() throws Exception {
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id="+second);
        try(var host=Robolectric.buildActivity(TagEditorActivity.class,intent()).setup()){
            drain();
            TagEditorActivity a=host.get();
            String hint=a.getString(R.string.tag_editor_draft_preview,2,1,1);
            assertEquals(a.getString(R.string.tag_editor_scope_save,hint),a.status.getText().toString());
            assertEquals(a.getString(R.string.tag_editor_scope_hint,hint),a.strip.getContentDescription());
            assertEquals(View.VISIBLE,a.status.getVisibility());
            assertEquals(2,a.previewAdapter.getItemCount());
            a.draft.toggle(unrelated,false);
            var holder=a.previewAdapter.onCreateViewHolder(a.strip,0);
            a.previewAdapter.onBindViewHolder(holder,1);
            assertTrue(holder.image.performClick());
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertTrue(holder.image.performLongClick());
            drain();
            var next=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(next);
            LibraryQuery q=LibraryQuery.parse(next.getStringExtra("query"));
            assertEquals(List.of(first),q.ids(db));
            assertEquals(2,a.draft.commit(context,null));
            assertTrue(tags(first).contains(unrelated));
            assertTrue(tags(second).contains(unrelated));
            db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id="+second);
            assertEquals(2,q.count(db));
            a.onFilesChanged();drain();
            assertEquals(View.GONE,a.status.getVisibility());
            assertEquals(2,a.draft.media.size());
        }
    }

    @Test public void allOfflineStaysInDraftAndLongPressRechecksFreshAvailability() {
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1");
        var open=new Intent(context,TagEditorActivity.class).putExtra("selection",SelectionStore.save(context,List.of(second)));
        try(var host=Robolectric.buildActivity(TagEditorActivity.class,open).setup()){
            drain();TagEditorActivity a=host.get();
            a.draft.toggle(unrelated,false);
            a.openPendingGallery();drain();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            assertTrue(a.draft.dirty());assertFalse(a.isFinishing());
            assertEquals(a.getString(R.string.tag_editor_scope_save,a.getString(R.string.tag_editor_draft_preview,1,0,1)),
                    a.status.getText().toString());
            assertEquals(0,scalar("SELECT COUNT(*) FROM global_search_media"));
            db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id="+second);
            a.openPendingGallery();drain();
            var next=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(next);
            assertEquals(List.of(second),LibraryQuery.parse(next.getStringExtra("query")).ids(db));
            assertTrue(a.draft.dirty());
            assertEquals(View.GONE,a.status.getVisibility());
        }
    }
    @After public void close(){ActivitySmokeTest.drain();if(db!=null)db.close();}
}
