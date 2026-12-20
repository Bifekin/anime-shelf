package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static com.animeshelf.app.AssistReviewTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w390dp-h844dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MappingVisualTest {
    final AssistReviewTest f=new AssistReviewTest();
    @Before public void setup()throws Exception{
        f.setup();
        map("发型 · 马尾","ponytail","side_ponytail","high_ponytail","short_ponytail","low_ponytail","braided_ponytail","front_ponytail");
        map("天空","blue_sky","sky","cloud","sunset");
        map("服饰","kimono","yukata","obi");
        map("发饰","heart_hair_ornament","hair_ornament","hair_ribbon","hairclip");
        map("白发","white_hair","grey_hair");
        map("初音未来","character:hatsune_miku");
        map("画师 · Kantoku","artist:kantoku");
        f.db.createTag("风景");
    }
    void map(String name,String... words){
        long id=f.db.createTag(name);
        for(String w:words)f.store.map(w,id);
    }
    @After public void close(){f.stop();}
    void capture(String name,View view,int w,int h)throws Exception{
        boolean panel=name.endsWith("-confirm")||name.endsWith("-filters")||name.endsWith("-term");
        for(int i=0;i<3;i++){
            settle();
            if(panel){
                view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
                view.layout(0,0,w,view.getMeasuredHeight());
            }else GalleryInteractionTest.layout(view,w,h);
            view.getViewTreeObserver().dispatchOnPreDraw();
        }
        h=view.getHeight();
        String dir=System.getProperty("assistScreens");
        if(dir==null)return;
        File file=new File(dir,name+".png");
        file.getParentFile().mkdirs();
        Bitmap screen=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(screen));
        try(var out=new FileOutputStream(file)){assertTrue(screen.compress(Bitmap.CompressFormat.PNG,100,out));}
        finally{screen.recycle();}
    }
    void exercise(String key,String theme,int w,int h)throws Exception{
        f.context.getSharedPreferences("display",0).edit().putString("theme",theme).commit();
        AssistStateHolder.setTranslationEnabled(f.context,true);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            capture(key+"-home",root,w,h);
            assertTrue(a.ready());
            assertTrue(a.rows.getCount()>=7);
            assertNotNull(containing(root,"初音未来"));
            var toggle=ActivitySmokeTest.text(root,"全部折叠");
            assertTrue(toggle.isShown());
            assertTrue(toggle.performClick());
            capture(key+"-folded",root,w,h);
            assertTrue(a.rows.allFolded());
            assertEquals("全部展开",((TextView)toggle).getText().toString());
            assertTrue(toggle.getWidth()>0&&toggle.getRight()<=w);
            for(int i=0;i<a.list.getChildCount();i++)
                assertEquals(View.GONE,((MappingRows.Section)a.list.getChildAt(i)).chips.getVisibility());
            assertTrue(toggle.performClick());
            capture(key+"-restored",root,w,h);
            assertFalse(a.rows.allFolded());
            assertEquals(View.VISIBLE,((MappingRows.Section)a.list.getChildAt(0)).chips.getVisibility());
            MappingIndex.Group first=null;
            for(int i=0;i<a.rows.getCount();i++){
                var g=(MappingIndex.Group)a.rows.getItem(i);
                if(g.tag().name().equals("发型 · 马尾"))first=g;
            }
            assertNotNull(first);
            a.list.setSelectionFromTop(1,0);
            capture(key+"-position",root,w,h);
            assertTrue(description(root,"为"+first.tag().name()+"添加关联").performClick());
            capture(key+"-add",root,w,h);
            assertEquals(first.tag(),a.page().adding);
            EditText field=child(root,EditText.class);
            field.setText("ponytail");settle();
            row(a.list,"key=folded_ponytail,");settle();
            field.setText("wide_ponytail");settle();
            row(a.list,"key=wide_ponytail,");settle();
            capture(key+"-selected",root,w,h);
            assertEquals(2,a.page().selected.size());
            assertNotNull(containing(root,"筛选外 1"));
            assertTrue(ActivitySmokeTest.text(root,"添加 2 项").performClick());settle();settle();
            assertEquals(first.tag().id(),f.store.mappings().get("folded_ponytail").longValue());
            assertEquals(first.tag().id(),f.store.mappings().get("wide_ponytail").longValue());
            assertEquals("wide_ponytail",field.getText().toString());
            a.onBackPressed();settle();
            assertTrue(ActivitySmokeTest.text(root,"模型特征").performClick());settle();
            assertFalse(toggle.isShown());
            assertEquals(91664,a.list.getCount());
            field.setText("hair");settle();
            capture(key+"-reverse",root,w,h);
            assertTrue(a.list.getCount()>200);
            a.dialogs.filter();settle();
            var form=dialog();
            var decor=form.getWindow().getDecorView();
            int width=Math.min(w,480);
            capture(key+"-filters",decor,width,Math.min(478,h));
            form.cancel();settle();
            assertTrue(ActivitySmokeTest.text(root,"图库标签").performClick());settle();
            assertEquals("",field.getText().toString());
            assertTrue(ActivitySmokeTest.text(root,"模型特征").performClick());settle();
            assertEquals("hair",field.getText().toString());
            a.dialogs.word(a.session.index.word("grey_hair"));
            capture(key+"-term",dialog().getWindow().getDecorView(),width,Math.min(h,372));
            dialog().cancel();settle();
            a.dialogs.word(a.session.index.word("character:hatsune_miku"));
            var roleRoot=dialog().getWindow().getDecorView();
            capture(key+"-role-term",roleRoot,width,Math.min(h,372));
            assertEquals("hatsune miku",containing(roleRoot,"hatsune miku").getText().toString());
            assertNotNull(containing(roleRoot,"手动关联「初音未来」"));
            dialog().cancel();settle();
            var target=a.session.snapshot.tags.values().stream().filter(t->t.name().equals("风景")).findFirst().orElseThrow();
            a.dialogs.prepare(List.of(a.session.index.word("grey_hair"),a.session.index.word("white_hair")),target);
            capture(key+"-confirm",dialog().getWindow().getDecorView(),width,Math.min(h,362));
            dialog().cancel();settle();
            assertTrue(f.store.mappings().get("white_hair")!=target.id());
        }
    }
    @Test public void fiveWordsOneSaveRotationUndoAndRetarget()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();
            AssistNavigationTest.readyMapping(a);
            var label=a.session.snapshot.tags.get(f.store.mappings().get("hair_ornament"));
            a.beginAdd(label);
            AssistNavigationTest.readyMapping(a);
            List<String> keys=List.of("star_hair_ornament","wing_hair_ornament","cat_hair_ornament","bone_hair_ornament","moon");
            for(String key:keys){
                child(a.findViewById(android.R.id.content),EditText.class).setText(key);
                AssistNavigationTest.readyMapping(a);
                row(a.list,"key="+key+",");
            }
            assertEquals(5,a.page().selected.size());
            host.recreate();settle();
            a=host.get();AssistNavigationTest.readyMapping(a);
            assertEquals(new LinkedHashSet<>(keys),a.page().selected);
            assertEquals("moon",a.page().text);
            assertEquals(label,a.page().adding);
            View root=a.findViewById(android.R.id.content);
            assertTrue(ActivitySmokeTest.text(root,"添加 5 项").performClick());
            host.recreate();settle();a=host.get();AssistNavigationTest.readyMapping(a);
            assertTrue(a.page().selected.isEmpty());
            assertEquals(5,a.session.undo.size());
            for(String key:keys)assertEquals(Long.valueOf(label.id()),f.store.mappings().get(key));
            a.undo();settle();AssistNavigationTest.readyMapping(a);
            for(String key:keys)assertFalse(f.store.mappings().containsKey(key));
            var key="sky";
            a.toggle(a.session.index.word(key));
            a.dialogs.prepare(a.selectedWords(),label);
            assertTrue(dialog().isShowing());
            assertTrue(containing(dialog().getWindow().getDecorView(),"改绑 1 项")!=null);
            dialog().cancel();settle();
            assertEquals("天空",a.session.snapshot.link(key).explicit().name());
            assertEquals(Set.of(key),a.page().selected);
        }
    }

    @Test public void foldAllKeepsAnchorSelectionAndOffscreenGroupsWithinThisVisit()throws Exception{
        var initial=f.store.mappings();
        var words=AssistRank.load(f.context).stream().filter(AssistRank::selectable)
                .map(AssistRank.Feature::key).filter(k->!initial.containsKey(k)).limit(40).toList();
        for(int i=0;i<words.size();i++)map("Test "+i,words.get(i));
        var before=f.store.mappings();
        var intent=AssistMappingActivity.intent(f.context,f.store.engine);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
            var a=host.get();
            AssistNavigationTest.readyMapping(a);
            View root=a.findViewById(android.R.id.content);
            a.list.scrollListBy(500);
            capture("fold-position",root,390,760);
            int start=a.list.getFirstVisiblePosition(),count=a.rows.getCount();
            assertTrue(start>0&&count>a.list.getChildCount());
            var index=a.session.index;
            var toggle=ActivitySmokeTest.text(root,"全部折叠");
            assertTrue(toggle.performClick());
            capture("fold-all",root,390,760);
            assertEquals(start,a.list.getFirstVisiblePosition());
            assertEquals(count,a.page().folded.size());
            assertSame(index,a.session.index);
            var section=(MappingRows.Section)a.list.getChildAt(0);
            section.header.performClick();
            assertEquals("全部折叠",((TextView)toggle).getText().toString());
            assertEquals(count-1,a.page().folded.size());
            section.header.performClick();
            assertEquals("全部展开",((TextView)toggle).getText().toString());
            var field=child(root,EditText.class);
            field.setText("blue_sky");AssistNavigationTest.readyMapping(a);
            assertEquals(1,a.rows.getCount());
            assertTrue(((MappingRows.Section)a.list.getChildAt(0)).header.performLongClick());
            assertTrue(toggle.performClick());
            assertEquals(Set.of("blue_sky"),a.page().selected);
            assertEquals(count-1,a.page().folded.size());
            assertEquals("blue_sky",a.page().text);
            a.exitSelection();
            field.setText("no_such_mapping_678904");AssistNavigationTest.readyMapping(a);
            assertFalse(toggle.isEnabled());
            field.setText("");AssistNavigationTest.readyMapping(a);
            assertTrue(toggle.isEnabled());
            assertTrue(toggle.performClick());
            assertTrue(ActivitySmokeTest.text(root,"模型特征").performClick());
            AssistNavigationTest.readyMapping(a);
            assertTrue(ActivitySmokeTest.text(root,"图库标签").performClick());
            AssistNavigationTest.readyMapping(a);
            assertTrue(a.rows.allFolded());
            host.recreate();AssistNavigationTest.readyMapping(host.get());
            assertTrue(host.get().rows.allFolded());
        }
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,intent).setup()){
            var a=host.get();
            AssistNavigationTest.readyMapping(a);
            assertTrue(a.page().folded.isEmpty());
            assertFalse(a.rows.allFolded());
            assertEquals(before,f.store.mappings());
        }
    }

    @Test public void longPressOnMatchedGroupMovesOnlyVisibleKeysUnlessExplicitlyExpanded()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();AssistNavigationTest.readyMapping(a);
            var root=a.findViewById(android.R.id.content);
            child(root,EditText.class).setText("blue_sky");
            AssistNavigationTest.readyMapping(a);
            var first=(MappingRows.Section)a.list.getChildAt(0);
            assertTrue(first.header.performLongClick());
            assertEquals(Set.of("blue_sky"),a.page().selected);
            a.dialogs.wholeGroups();
            assertNotNull(containing(dialog().getWindow().getDecorView(),"另外选中 3 项"));
            dialog().getButton(-1).performClick();settle();
            assertEquals(Set.of("blue_sky","sky","cloud","sunset"),a.page().selected);
            a.selectVisible(false);
            assertEquals(Set.of("sky","cloud","sunset"),a.page().selected);
            a.exitSelection();
            assertTrue(a.page().selected.isEmpty());
        }
    }

    @Test public void newTargetIsOnlyCreatedAtFinalConfirmationAndKeptOnUndo()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();AssistNavigationTest.readyMapping(a);
            var root=a.findViewById(android.R.id.content);
            description(root,"新增映射").performClick();settle();
            var picker=dialog();
            child(picker.getWindow().getDecorView(),EditText.class).setText("月色");settle();
            picker.getButton(-1).performClick();settle();AssistNavigationTest.readyMapping(a);
            assertFalse(TagDraft.load(f.db,List.of()).names.containsKey("月色"));
            a.toggle(a.session.index.word("moon"));
            assertTrue(ActivitySmokeTest.text(root,"添加 1 项").performClick());
            assertFalse(TagDraft.load(f.db,List.of()).names.containsKey("月色"));
            dialog().getButton(-1).performClick();settle();AssistNavigationTest.readyMapping(a);
            long id=f.store.mappings().get("moon");
            assertEquals("月色",f.db.getTag(id).name);
            assertEquals(id,a.page().adding.id());
            a.undo();settle();AssistNavigationTest.readyMapping(a);
            assertFalse(f.store.mappings().containsKey("moon"));
            assertEquals("月色",f.db.getTag(id).name);
        }
    }
    @Test public void overflowListAndSelectAllStayWithinSearch()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();AssistNavigationTest.readyMapping(a);
            var root=a.findViewById(android.R.id.content);
            child(root,EditText.class).setText("hair");
            AssistNavigationTest.readyMapping(a);
            var tag=a.session.snapshot.link("hair_ornament").explicit();
            a.details(tag);AssistNavigationTest.readyMapping(a);
            assertEquals("hair",a.page().text);
            assertEquals(4,a.list.getCount());
            child(root,EditText.class).setText("hair_ornament");
            AssistNavigationTest.readyMapping(a);
            a.selectVisible(true);
            assertEquals(Set.of("hair_ornament","heart_hair_ornament"),a.page().selected);
            a.dialogs.picked();settle();
            ListView selected=child(dialog().getWindow().getDecorView(),ListView.class);
            selected.performItemClick(null,0,0);
            dialog().getButton(-1).performClick();settle();
            assertEquals(1,a.page().selected.size());
            a.onBackPressed();a.onBackPressed();AssistNavigationTest.readyMapping(a);
            assertEquals("hair",a.page().text);
        }
    }

    @Test public void submitFromBackDoesNotCancelLargePreflight()throws Exception{
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();AssistNavigationTest.readyMapping(a);
            var tag=a.session.snapshot.link("hair_ornament").explicit();
            a.beginAdd(tag);AssistNavigationTest.readyMapping(a);
            child(a.findViewById(android.R.id.content),EditText.class).setText("hair");
            a.applyFilters(1,3,false,false);
            AssistNavigationTest.readyMapping(a);
            a.selectVisible(true);
            var keys=Set.copyOf(a.page().selected);
            assertTrue(keys.size()>=128);
            a.onBackPressed();settle();
            dialog().getButton(-1).performClick();
            for(int i=0;i<6&&!a.page().selected.isEmpty();i++)settle();
            assertEquals(keys.size(),a.session.undo.size());
            var links=f.store.mappings();
            for(String k:keys)assertEquals(Long.valueOf(tag.id()),links.get(k));
        }
    }
    private void translationMenu(AssistMappingActivity a,boolean wasEnabled){
        PopupMenu menu=a.openMoreMenu();
        for(int i=0;i<menu.getMenu().size();i++)assertNotEquals("多选",menu.getMenu().getItem(i).getTitle());
        MenuItem toggle=AssistNavigationTest.item(menu.getMenu(),"翻译模型标签");
        assertTrue(toggle.isCheckable());
        assertEquals(wasEnabled,toggle.isChecked());
        assertTrue(menu.getMenu().performIdentifierAction(toggle.getItemId(),0));
        menu.dismiss();settle();
        assertEquals(!wasEnabled,AssistStateHolder.translationEnabled(f.context));
    }

    @Test public void sharedMenuKeepsSelectionAndOnlyChangesTheVisibleTranslation()throws Exception{
        map("blue hair","2004","cake");
        var before=f.store.mappings();
        AssistStateHolder.setTranslationEnabled(f.context,false);
        try(var host=Robolectric.buildActivity(AssistMappingActivity.class,AssistMappingActivity.intent(f.context,f.store.engine)).setup()){
            var a=host.get();
            View root=a.findViewById(android.R.id.content);
            capture("translation-off-home",root,390,844);
            var index=a.session.index;
            TextView cake=containing(root,"cake");
            assertNotNull(cake);
            assertEquals("cake",cake.getText().toString());
            assertFalse(cake.getContentDescription().toString().contains("蛋糕"));
            assertTrue(cake.performLongClick());
            assertEquals(Set.of("cake"),a.page().selected);
            translationMenu(a,false);
            capture("translation-selected-home",root,390,844);
            assertSame(index,a.session.index);
            assertEquals(Set.of("cake"),a.page().selected);
            a.exitSelection();
            capture("translation-on-home",root,390,844);
            cake=containing(root,"cake");
            assertEquals("cake  蛋糕",cake.getText().toString());
            assertEquals("2004  2004年",containing(root,"2004").getText().toString());
            android.text.Spanned label=(android.text.Spanned)cake.getText();
            assertTrue(label.getSpans(6,8,android.text.style.RelativeSizeSpan.class)[0].getSizeChange()<1f);
            assertEquals(a.ui.muted,label.getSpans(6,8,android.text.style.ForegroundColorSpan.class)[0].getForegroundColor());
            assertTrue(cake.performClick());
            var panel=dialog().getWindow().getDecorView();
            capture("cake-term",panel,390,380);
            assertNull(ActivitySmokeTest.text(panel,"多选"));
            assertNull(ActivitySmokeTest.text(panel,"复制原文"));
            assertNull(containing(panel,"普通标签  ·  cake"));
            assertNotNull(containing(panel,"手动关联「blue hair」"));
            assertTrue(containing(panel,"cake").performLongClick());
            assertTrue(dialog().isShowing());
            assertEquals("已复制 cake",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            dialog().dismiss();settle();
            translationMenu(a,true);
            capture("translation-hidden-home",root,390,844);
            assertEquals("cake",containing(root,"cake").getText().toString());
            assertNull(containing(root,"蛋糕"));
            assertNull(containing(root,"2004年"));
            a.dialogs.word(index.word("character:hatsune_miku"));
            panel=dialog().getWindow().getDecorView();
            capture("translation-hidden-term",panel,390,380);
            TextView heading=containing(panel,"hatsune miku");
            assertEquals("hatsune miku",heading.getText().toString());
            assertTrue(heading.performLongClick());
            var cb=a.getSystemService(android.content.ClipboardManager.class);
            assertEquals("hatsune_miku",cb.getPrimaryClip().getItemAt(0).getText().toString());
            assertEquals("已复制 hatsune_miku",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertTrue(description(panel,"复制完整键").performClick());
            assertEquals("character:hatsune_miku",cb.getPrimaryClip().getItemAt(0).getText().toString());
            dialog().cancel();settle();
            assertEquals(before,f.store.mappings());
        }
    }

    @Test public void phone()throws Exception{exercise("phone","light",390,844);}
    @Test @Config(qualifiers="zh-rCN-w320dp-h640dp-night-mdpi")
    public void compact()throws Exception{exercise("compact","dark",320,640);}
    @Test @Config(qualifiers="zh-rCN-w740dp-h390dp-land-notnight-mdpi")
    public void landscape()throws Exception{exercise("land","light",740,390);}
    @Test @Config(qualifiers="zh-rCN-w800dp-h1000dp-night-mdpi")
    public void tablet()throws Exception{exercise("tablet","dark",800,1000);}
    @Test @Config(qualifiers="zh-rCN-w360dp-h780dp-night-mdpi")
    public void largeText()throws Exception{
        RuntimeEnvironment.setFontScale(1.3f);
        try{exercise("large","dark",360,780);}finally{RuntimeEnvironment.setFontScale(1);}
    }
}
