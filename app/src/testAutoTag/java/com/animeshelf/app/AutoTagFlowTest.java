package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AutoTagFlowTest {
    Context context;AppDatabase db;AutoTagStore store;
    @Before public void clean()throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);store=new AutoTagStore(db);
    }
    Models.MediaItem image(String name,String folder)throws Exception{
        Models.MediaItem row=new Models.MediaItem();row.uri="content://autotag-fixture/"+name+".png";
        contents(row.uri,name);
        row.name=name+".png";row.relativePath=folder;row.width=100;row.height=100;row.size=name.length();row.dateModified=123;
        row.id=db.upsertMedia(row);return db.getMedia(row.id);
    }
    private void contents(String uri,String contents){
        Shadows.shadowOf(context.getContentResolver()).registerInputStreamSupplier(android.net.Uri.parse(uri),
                ()->new ByteArrayInputStream(contents.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    @Test public void harukaCandidatesRespectScopeExclusionsAndManualTags()throws Exception{
        Models.MediaItem labeled=image("labeled","Pictures/A/");
        Models.MediaItem candidate=image("candidate","Pictures/A/");
        Models.MediaItem other=image("other","Pictures/B/");
        long tag=db.createTag("蓝天");
        db.addTagToMedia(labeled.id,tag,"MANUAL",1);
        AssistStore assist=new AssistStore(db,AssistEngine.HARUKA);
        List<AssistRank.Feature> features=AssistRank.load(context,assist.engine);
        AssistRank.Feature sky=features.stream().filter(f->f.key.equals("blue_sky")).findFirst().orElseThrow();
        assist.map(sky.key(),tag);
        byte[] scores=new byte[features.size()];
        scores[sky.id]=(byte)230;
        assist.start("scan",assist.engine.request(AssistScanService.scope(new LibraryQuery().json(),tag)));
        for(Models.MediaItem m:List.of(labeled,candidate,other))
            assertTrue(assist.cache(m,m.name,AssistStore.pack(scores),"scan"));
        LibraryQuery all=new LibraryQuery();
        LibraryQuery folder=new LibraryQuery();folder.mode="folder";folder.folder="primary|Pictures/A";
        assertArrayEquals(new int[]{2,2},assist.counts(folder));
        assertEquals(Set.of(candidate.id,other.id),AssistRank.backfill(assist,features,all,tag,List.of(),Set.of(),()->false).scores().keySet());
        assertEquals(Set.of(candidate.id),AssistRank.backfill(assist,features,folder,tag,List.of(),Set.of(),()->false).scores().keySet());
        assertEquals(1,store.exclude(tag,List.of(candidate),false));
        assertEquals(Set.of(other.id),AssistRank.backfill(assist,features,all,tag,List.of(),Set.of(),()->false).scores().keySet());
        assertEquals(1,store.exclude(tag,List.of(candidate),true));
        assertEquals(Set.of(candidate.id),AssistRank.backfill(assist,features,all,tag,List.of(),Set.of(other.id),()->false).scores().keySet());
        assertTrue(db.getTagsForMedia(candidate.id).isEmpty());
    }
    @Test public void applyAndUndoOnlyTouchNewRelationsAndQueueMetadata()throws Exception{
        Models.MediaItem a=image("old","Pictures/A/"),b=image("new","Pictures/A/"),c=image("manual-again","Pictures/A/");
        long tag=db.createTag("双马尾"),other=db.createTag("角色A");
        db.addTagToMedia(a.id,tag,"MANUAL",1);
        db.addTagToMedia(b.id,other,"MANUAL",1);
        assertEquals(2,store.apply(tag,List.of(a,b,b,c)));
        long batch=store.lastBatch(tag);assertTrue(batch>0);
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT status FROM sidecar_jobs WHERE media_id=?",new String[]{""+b.id})){
            assertTrue(q.moveToFirst());assertEquals("PENDING",q.getString(0));
        }
        db.removeTagFromMedia(c.id,tag);db.addTagToMedia(c.id,tag,"MANUAL",1);
        assertEquals(1,store.undo(tag,batch));
        assertEquals(0,store.lastBatch(tag));
        assertEquals(List.of(tag),tagIds(a));assertEquals(List.of(other),tagIds(b));assertEquals(List.of(tag),tagIds(c));
        assertFalse(new File(context.getCacheDir(),"autotag-new.xmp").exists());
    }
    private List<Long> tagIds(Models.MediaItem media){
        List<Long> ids=new ArrayList<>();for(Models.Tag t:db.getTagsForMedia(media.id))ids.add(t.id);return ids;
    }
    @Test public void recognitionPollingOnlyRunsWhileActiveAndStopsOnCompletion(){
        long tag=db.createTag("后台标注");
        boolean old=AssistScanService.running;
        AssistScanService.running=false;
        try(var host=Robolectric.buildActivity(AutoTagActivity.class,
                new Intent(context,AutoTagActivity.class).putExtra("tag",tag)).setup().visible()){
            var activity=host.get();
            Runnable tick=org.robolectric.util.ReflectionHelpers.getField(activity,"tick");
            View status=org.robolectric.util.ReflectionHelpers.getField(activity,"status");
            var main=Shadows.shadowOf(Looper.getMainLooper());
            assertFalse(status.getHandler().hasCallbacks(tick));
            AssistScanService.running=true;
            ModelTasks.changed(activity,ModelTasks.ASSIST);
            main.idle();
            assertTrue(status.getHandler().hasCallbacks(tick));
            AssistScanService.running=false;
            ModelTasks.changed(activity,ModelTasks.ASSIST);
            main.idle();
            assertFalse(status.getHandler().hasCallbacks(tick));
        }finally{AssistScanService.running=old;}
    }
    @Test public void tagEntryUsesRecognitionWithoutAnIndependentVisualIndex()throws Exception{
        long tag=db.createTag("新建空标签");
        try(ActivityController<AutoTagActivity> controller=Robolectric.buildActivity(AutoTagActivity.class,
                new Intent(context,AutoTagActivity.class).putExtra("tag",tag)).setup()){
            AutoTagActivity activity=controller.get();View root=activity.getWindow().getDecorView();
            assertNotNull(button(root,"搜索范围"));assertNotNull(button(root,"挑选示例"));assertNotNull(button(root,"识别图片"));
            assertNull(button(root,"示例索引"));
            assertFalse(button(root,"批量应用").isEnabled());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
        }
        db.deleteTag(tag);
        try(ActivityController<AutoTagActivity> controller=Robolectric.buildActivity(AutoTagActivity.class,
                new Intent(context,AutoTagActivity.class).putExtra("tag",tag)).setup()){
            assertTrue(controller.get().isFinishing());
        }
    }
    private static Button button(View view,String title){
        if(view instanceof Button&&title.contentEquals(((Button)view).getText()))return (Button)view;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){Button b=button(group.getChildAt(i),title);if(b!=null)return b;}}
        return null;
    }
}
