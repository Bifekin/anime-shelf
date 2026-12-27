package com.animeshelf.app;

import android.content.Intent;
import android.view.View;
import android.widget.EditText;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import java.util.*;
import static com.animeshelf.app.AssistReviewTest.*;
import static com.animeshelf.app.AssistRecyclerTestUi.reviewGrid;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MappingBatchTest {
    final AssistProgressVisualTest scene=new AssistProgressVisualTest();
    final MappingVisualTest renderer=new MappingVisualTest();
    AssistReviewTest f;
    @Before public void start()throws Exception{
        scene.prepare();
        f=ReflectionHelpers.getField(scene,"f");
        f.select();
        AssistStateHolder.setTranslationEnabled(f.context,true);
    }
    @After public void stop(){scene.close();}
    private Intent request(){
        return AssistMappingActivity.intent(f.context,f.store.engine).putExtra("selection",f.selection)
                .putExtra("libraryEpoch",f.db.fileEpoch());
    }
    private void waitFor(AssistMappingActivity a){
        for(int i=0;i<8;i++){
            settle();
            if(a.ready())return;
        }
        fail("No usable mapping result");
    }
    private static View panel(){return dialog().getWindow().getDecorView();}
    private static View text(View view,String title){
        View t=ActivitySmokeTest.text(view,title);
        assertNotNull(title,t);
        return t;
    }
    private static void tap(View view,String title){
        assertTrue(text(view,title).performClick());
        settle();
    }

    @Test public void visitOnlyReadsSelectionOnDemandAndPreservesEdits()throws Exception{
        var original=f.store.mappings();
        Intent intent;
        try(var host=f.open()){
            AssistMappingManager.open(host.get(),host.get().currentStore(),()->{});
            intent=Shadows.shadowOf(host.get()).getNextStartedActivity();
            assertEquals(f.selection,intent.getStringExtra("selection"));
            assertEquals(f.db.fileEpoch(),intent.getLongExtra("libraryEpoch",-1));
            assertEquals(3,intent.getExtras().size());
        }
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            waitFor(a);
            assertNull(a.batch.result());
            tap(root,"模型特征");waitFor(a);
            assertNull(a.batch.result());
            assertTrue(a.list.getHeight()>260);
            var featureSort=a.openSort();
            assertTrue(text(featureSort.getContentView(),"模型特征名称").isSelected());
            assertFalse(text(featureSort.getContentView(),"图库标签名称").isSelected());
            tap(featureSort.getContentView(),"图库标签名称");waitFor(a);
            assertEquals("tag",a.page().query().sort());
            assertTrue(featureSort.isShowing());
            featureSort.dismiss();
            tap(root,"本批出现");waitFor(a);
            renderer.capture("hits-phone",root,390,844);
            MappingHits data=a.batch.result();
            assertNotNull(data);
            assertEquals(48,data.total);
            assertEquals(48,data.count("kimono"));
            assertEquals(33,data.count("blue_sky"));
            assertEquals("kimono",((MappingIndex.Word)a.rows.getItem(0)).key());
            assertNotNull(containing(root,"已识别 48 / 48"));
            tap(root,"筛选");
            renderer.capture("hits-filters",panel(),390,500);
            tap(panel(),"未关联");tap(panel(),"应用");waitFor(a);
            renderer.capture("hits-new",root,390,844);
            assertSame(data,a.batch.result());
            assertNull(containing(root,"blue sky"));
            var sort=a.openSort();
            assertTrue(text(sort.getContentView(),"命中张数").isSelected());
            assertTrue(text(sort.getContentView(),"降序").isSelected());
            tap(sort.getContentView(),"升序");waitFor(a);
            assertFalse(sort.isShowing());
            assertEquals("kimono",((MappingIndex.Word)a.rows.getItem(a.rows.getCount()-1)).key());
            child(root,EditText.class).setText("和服");waitFor(a);
            assertEquals(1,a.rows.getCount());
            assertSame(data,a.batch.result());
            a.click(a.session.index.word("kimono"));
            renderer.capture("hits-term",panel(),390,320);
            assertNotNull(containing(panel(),"本批命中 48 张"));
            tap(panel(),"查看样图");settle();
            assertEquals(24,reviewGrid(panel()).count());
            tap(panel(),"查看更多");settle();
            assertEquals(48,reviewGrid(panel()).count());
            dialog().cancel();settle();
            assertEquals("和服",a.page().text);
            assertSame(data,a.batch.result());
            a.toggle(a.session.index.word("kimono"));
            tap(root,"样图");settle();
            assertEquals(24,reviewGrid(panel()).count());
            host.pause();settle();
            assertFalse(dialog().isShowing());
            assertNull(a.batch.result());
            assertEquals(0,a.rows.getCount());
            assertNull(containing(root,"已识别 48 / 48"));
            host.resume();waitFor(a);
            assertEquals(Set.of("kimono"),a.page().selected);
            assertEquals(48,a.batch.result().count("kimono"));
            assertEquals(original,f.store.mappings());
            var tag=a.session.snapshot.tags.values().stream().filter(t->t.name().equals("蓝天")).findFirst().orElseThrow();
            a.dialogs.prepare(a.selectedWords(),tag);
            assertEquals(original,f.store.mappings());
            assertTrue(dialog().getButton(-1).performClick());
            waitFor(a);
            assertEquals(Long.valueOf(tag.id()),f.store.mappings().get("kimono"));
            assertEquals(0,a.rows.getCount());
            assertEquals(48,a.batch.result().count("kimono"));
            assertTrue(a.session.index.hasChanges());
            assertTrue(a.session.index.recent(tag));
            a.undo();waitFor(a);
            assertEquals(original,f.store.mappings());
            assertEquals(1,a.rows.getCount());
            child(root,EditText.class).setText("");waitFor(a);
            tap(root,"未关联");tap(panel(),"本次改动");tap(panel(),"应用");waitFor(a);
            assertEquals(1,a.rows.getCount());
            assertEquals("kimono",((MappingIndex.Word)a.rows.getItem(0)).key());
            tap(root,"本批出现");waitFor(a);
            assertTrue(a.page().changedOnly);
            assertEquals(1,a.rows.getCount());
            var panelSort=a.openSort();
            assertTrue(text(panelSort.getContentView(),"本次改动顺序").isSelected());
            assertTrue(text(panelSort.getContentView(),"降序").isSelected());
            panelSort.dismiss();
            host.recreate();waitFor(host.get());
            assertTrue(host.get().session.index.hasChanges());
        }
    }

    @Test public void emptyOrLostSelectionNeverReturnsDictionaryHitsOrOldThumbnails()throws Exception{
        for(String key:List.of(SelectionStore.save(f.context,List.of()),UUID.randomUUID().toString())){
            try(var host=Robolectric.buildActivity(AssistMappingActivity.class,request().putExtra("selection",key)).setup()){
                var a=host.get();
                var root=a.findViewById(android.R.id.content);
                waitFor(a);
                tap(root,"模型特征");waitFor(a);
                tap(root,"本批出现");settle();
                assertNull(a.batch.result());
                assertEquals(0,a.rows.getCount());
                assertNotNull(containing(root,"选区不可用"));
                tap(root,"本批出现");waitFor(a);
                assertTrue(a.rows.getCount()>90000);
            }
        }
    }

    @Test public void missingReferenceDoesNotBroadenAndAutomaticLinkIsExplicitlyLabelled()throws Exception{
        f.db.createTag("kimono");
        for(var i:List.of(AssistMappingActivity.intent(f.context,f.store.engine),
                request().putExtra("assistEngine","unavailable"),request().putExtra("libraryEpoch",f.db.fileEpoch()+1))){
            try(var host=Robolectric.buildActivity(AssistMappingActivity.class,i).setup()){
                var a=host.get();
                View root=a.findViewById(android.R.id.content);
                waitFor(a);
                tap(root,"模型特征");waitFor(a);
                assertFalse(text(root,"本批出现").isEnabled());
                a.click(a.session.index.word("kimono"));
                assertNotNull(containing(panel(),"自动匹配「kimono」"));
                assertNull(containing(panel(),"查看样图"));
                dialog().cancel();settle();
                assertNull(a.batch.result());
            }
        }
    }

    @Test public void directSampleLookupAndCanceledLoadsAreBoundToTheActivePage()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,request()).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            waitFor(a);
            var sky=a.session.index.word("blue_sky");
            a.click(sky);
            text(panel(),"查看样图").performClick();
            dialog().cancel();settle();
            assertNull(a.batch.result());
            assertFalse(dialog().isShowing());
            a.click(sky);tap(panel(),"查看样图");settle();
            assertEquals(24,reviewGrid(panel()).count());
            assertNotNull(containing(panel(),"24 / 33"));
            a.onFilesChanged();settle();
            assertFalse(dialog().isShowing());
            assertNull(a.batch.result());
            tap(root,"模型特征");waitFor(a);
            text(root,"本批出现").performClick();
            text(root,"本批出现").performClick();
            waitFor(a);
            assertFalse(a.page().batch);
            assertTrue(a.rows.getCount()>90000);
            assertNull(a.batch.result());
        }
    }
}
