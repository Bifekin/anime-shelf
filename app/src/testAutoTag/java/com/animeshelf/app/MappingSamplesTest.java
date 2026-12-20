package com.animeshelf.app;

import android.os.Looper;
import android.view.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

import static com.animeshelf.app.AssistRecyclerTestUi.reviewGrid;
import static com.animeshelf.app.AssistReviewTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MappingSamplesTest {
    private final AssistProgressVisualTest scene=new AssistProgressVisualTest();
    private final MappingVisualTest screens=new MappingVisualTest();
    private AssistReviewTest f;

    @Before public void start()throws Exception{
        scene.prepare();
        f=ReflectionHelpers.getField(scene,"f");
    }
    @After public void stop(){scene.close();}

    private static void await(BooleanSupplier done)throws Exception{
        long until=System.nanoTime()+5_000_000_000L;
        while(!done.getAsBoolean()&&System.nanoTime()<until){
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16));
            Thread.sleep(8);
        }
        assertTrue(done.getAsBoolean());
    }

    private void exercise(String name,String theme,int w,int h,boolean confidence)throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        f.context.getSharedPreferences("assist",0).edit().putBoolean("translateModelTags",confidence)
                .putBoolean("showConfidence",confidence).commit();
        var intent=AssistMappingActivity.intent(f.context,f.store.engine);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
            var a=host.get();
            settle();
            assertTrue(ActivitySmokeTest.text(a.findViewById(android.R.id.content),"模型特征").performClick());
            settle();
            var more=new AtomicInteger();
            var closed=new AtomicInteger();
            var word=a.session.index.word("kimono");
            assertNotNull(word);
            var ids=f.images.stream().map(item->item.id).toList();
            var hits=MappingHits.load(f.store,ids,a.session.snapshot,()->false,n->{});
            assertEquals(48,hits.count(word.key()));
            var panel=new MappingSamples(a,word,hits,more::incrementAndGet,closed::incrementAndGet);
            var sheet=dialog();
            var root=sheet.getWindow().getDecorView();
            assertNotNull(containing(root,"正在读取本批样图"));
            var firstPage=hits.samples(word.key(),0,24,()->false);
            var first=firstPage.stream().map(MappingHits.Sample::item).toList();
            Map<Long,Integer> scores=new HashMap<>();
            firstPage.forEach(hit->scores.put(hit.item().id,hit.score()));
            panel.append(first,scores,true);
            var area=sheet.getWindow().getAttributes();
            screens.capture("sample-"+name,root,area.width,area.height);
            var rows=reviewGrid(root);
            assertEquals(24,rows.count());
            assertFalse(rows.hold(0));
            assertEquals(confidence,containing(root,"和服")!=null);
            assertEquals(confidence,containing(root,"96%")!=null);
            assertNotNull(containing(root,"24 / 48"));
            assertNotNull(containing(root,"未关联"));
            assertNull(containing(root,"加入本批"));
            assertTrue(rows.view.getHeight()>60);
            if(name.equals("phone")){
                var grid=(AssistThumbnailGrid)rows.view;
                grid.scrollBy(0,135);
                var original=grid.anchor();
                assertNotNull(original);
                View next=ActivitySmokeTest.text(root,"查看更多");
                assertTrue(next.performClick());
                next.performClick();
                assertEquals(1,more.get());
                var secondPage=hits.samples(word.key(),24,24,()->false);
                panel.append(secondPage.stream().map(MappingHits.Sample::item).toList(),Map.of(),false);
                screens.capture("sample-appended",root,area.width,area.height);
                assertEquals(48,rows.count());
                assertEquals(original.id(),grid.anchor().id());
                assertEquals(original.offset(),grid.anchor().offset());
                assertEquals(View.INVISIBLE,next.getVisibility());
                assertTrue(rows.tap(5));
                var photo=ShadowDialog.getLatestDialog();
                var content=photo.getWindow().getDecorView();
                var image=child(content,ZoomImageView.class);
                assertNotNull(image);
                await(()->image.getDrawable()!=null);
                assertNotNull(containing(content,"6 / 48"));
                screens.capture("sample-photo",content,w,h);
                photo.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_RIGHT));
                await(()->image.getDrawable()!=null);
                assertNotNull(containing(content,"7 / 48"));
                photo.cancel();settle();
                assertNull(image.getDrawable());
                assertEquals(original.id(),grid.anchor().id());
                assertEquals(original.offset(),grid.anchor().offset());
                assertNull(Shadows.shadowOf(a).getNextStartedActivity());
                assertEquals(0,closed.get());
                // The next preview must not reuse a previously visible photo's cached bitmap.
                f.store.db().execSQL("UPDATE media SET excluded=1 WHERE id=?",new Object[]{rows.idAt(5)});
                assertTrue(rows.tap(5));
                await(()->closed.get()==1);
                assertFalse(sheet.isShowing());
            }else{
                assertTrue(description(root,"关闭样图").performClick());
            }
            panel.close();
            panel.append(first,scores,true);
            assertEquals(1,closed.get());
            assertEquals(0,rows.count());
            assertFalse(rows.tap(0));
            assertFalse(a.session.changed);
        }
    }

    @Test public void phone()throws Exception{exercise("phone","light",390,844,true);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compact()throws Exception{exercise("compact","dark",320,640,false);}
    @Test @Config(qualifiers="zh-rCN-w740dp-h390dp-land-notnight-mdpi")
    public void landscape()throws Exception{exercise("land","light",740,390,true);}
    @Test @Config(qualifiers="zh-rCN-w800dp-h1000dp-night-mdpi")
    public void tablet()throws Exception{exercise("tablet","dark",800,1000,true);}
    @Test @Config(qualifiers="zh-rCN-w360dp-h780dp-night-mdpi")
    public void large()throws Exception{
        RuntimeEnvironment.setFontScale(1.3f);
        try{exercise("large","dark",360,780,true);}finally{RuntimeEnvironment.setFontScale(1);}
    }
}
