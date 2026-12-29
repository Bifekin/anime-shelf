package com.animeshelf.app;

import static com.animeshelf.app.AssistRecyclerTestUi.*;
import static com.animeshelf.app.AssistNavigationTest.awaitLinkedReview;
import static com.animeshelf.app.AssistNavigationTest.reviewCandidate;

import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AssistReviewTest {
    Context context;AppDatabase db;AssistStore store;String selection,spec;
    List<Models.MediaItem> images=new ArrayList<>();
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);store=new AssistStore(db);
        AssistEngine.HARUKA.select(context);store.start("fixtures","fixtures");
        AssistScanService.running=false;AssistScanService.liveToken=null;AssistScanService.pausing=false;
    }
    @After public void stop(){AssistScanService.running=false;AssistScanService.liveToken=null;AssistScanService.pausing=false;}
    Models.MediaItem image(String name,String... scores)throws Exception{
        return imageWithUri(name,"content://test/"+name,scores);
    }
    private Models.MediaItem imageWithUri(String name,String uri,String... scores)throws Exception{
        Models.MediaItem image=new Models.MediaItem();image.name=name;image.uri=uri;image.width=100;image.height=100;image.size=1024;image.dateModified=10;
        image=db.getMedia(db.upsertMedia(image));byte[] raw=new byte[AssistEngine.HARUKA.outputs];
        List<AssistRank.Feature> vocabulary=AssistRank.load(context);
        for(String score:scores){String[] parts=score.split("=");AssistRank.Feature f=vocabulary.stream().filter(x->x.key.equals(parts[0])).findFirst().orElseThrow();raw[f.id]=(byte)Integer.parseInt(parts[1]);}
        assertTrue(store.cache(image,name,AssistStore.pack(raw),"fixtures"));images.add(image);return image;
    }
    void select(){selection=SelectionStore.save(context,images.stream().map(m->m.id).toList());spec=AssistEngine.HARUKA.request(AssistScanService.selection(selection));}
    ActivityController<AssistActivity> open(){
        if(selection==null)select();
        var host=Robolectric.buildActivity(AssistActivity.class,new Intent(context,AssistActivity.class).putExtra("selection",selection)).setup();settle();return host;
    }
    static void settle(){ActivitySmokeTest.drain();ActivitySmokeTest.drain();}
    static View description(View root,String name){
        if(name.contentEquals(Objects.toString(root.getContentDescription(),"")))return root;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){View found=description(group.getChildAt(i),name);if(found!=null)return found;}
        return null;
    }
    static <T extends View> T child(View root,Class<T> type){
        if(type.isInstance(root))return type.cast(root);
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){T found=child(group.getChildAt(i),type);if(found!=null)return found;}
        return null;
    }
    static void row(ListView list,String text){
        for(int i=0;i<list.getCount();i++)if(list.getAdapter().getItem(i).toString().contains(text)){list.performItemClick(null,i,list.getAdapter().getItemId(i));return;}
        fail("Missing row: "+text);
    }
    static void row(Rows rows,String text){
        for(int i=1;i<rows.count();i++)if(rows.textAt(i).contains(text)){
            boolean candidate=rows.adapter.lines().get(i-1).key().startsWith("r:");
            assertTrue(rows.tap(i));
            if(candidate){
                try{TaskUi.interactionWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);}
                catch(Exception e){throw new AssertionError(e);}
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            }
            return;
        }
        fail("Missing row: "+text);
    }
    static void action(String name){View button=ActivitySmokeTest.text(dialog().getWindow().getDecorView(),name);assertNotNull("Missing action "+name,button);button.performClick();settle();}
    static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    static TextView containing(View root,String text){
        if(root instanceof TextView view&&view.getText().toString().contains(text))return view;
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){TextView found=containing(group.getChildAt(i),text);if(found!=null)return found;}
        return null;
    }
    static String message(){return ((TextView)dialog().findViewById(android.R.id.message)).getText().toString();}
    static void call(AssistActivity activity,String method)throws Exception{var m=AssistActivity.class.getDeclaredMethod(method);m.setAccessible(true);m.invoke(activity);settle();}
    @Test public void toolbarApplySummarizesDistinctTagsAndUndoListsOnlyAddedRelations()throws Exception{
        long sky=db.createTag("蓝天"),original=db.createTag("原有标签");
        store.link("blue_sky",sky);
        Models.MediaItem a=image("a","blue_sky=240","kimono=240"),b=image("b","blue_sky=240","kimono=240");
        db.addTagToMedia(b.id,sky,"MANUAL",1);db.addTagToMedia(a.id,original,"MANUAL",1);
        try(var host=open()){
            AssistActivity activity=host.get();View root=activity.findViewById(android.R.id.content);Rows rows=recommendationRows(root);
            View apply=description(root,"应用已确认标签");assertTrue(apply instanceof Button);assertFalse(apply.isEnabled());
            View footer=containing(root,"待应用 0 项");assertFalse(footer instanceof Button);assertFalse(footer.isEnabled());
            assertTrue(ActivitySmokeTest.text(root,"全部").performClick());settle();
            row(rows,"蓝天 · ");settle();action("加入本批");
            assertEquals("蓝天 · 1/2 · 已核对 1 张",rows.textAt(AssistNavigationTest.indexOf(rows,"蓝天 · ")));
            row(rows,"发现新特征");row(rows,"kimono · ");
            var candidate=reviewCandidate();
            action("新建标签");
            assertTrue(dialog().getButton(-1).performClick());
            assertTrue(ActivitySmokeTest.text(awaitLinkedReview(candidate,"加入本批"),"加入本批").performClick());
            settle();
            assertEquals("kimono · 2/2 · 已核对 2 张",rows.textAt(AssistNavigationTest.indexOf(rows,"kimono · ")));
            assertNotNull(containing(root,"待应用 2 项"));assertTrue(apply.isEnabled());apply.performClick();settle();
            assertEquals("应用 2 项标签",Shadows.shadowOf(dialog()).getTitle());
            assertTrue(message().contains("本次写入图库，未写入 XMP"));
            assertTrue(message().contains("蓝天 · 1 张"));assertTrue(message().contains("新增 · kimono · 2 张"));
            assertNotNull(TagDraft.load(db,List.of()).names.get("kimono"));
            var release=new java.util.concurrent.CountDownLatch(1);
            TaskUi.annotationWorker.execute(()->{
                try{release.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            });
            try{
                dialog().getButton(-1).performClick();
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertNotNull(containing(root,"正在应用标签"));
                assertFalse(apply.isEnabled());
                row(rows,"角色候选");
                assertTrue(AssistNavigationTest.indexOf(rows,"没有把握足够的角色候选")>=0);
            }finally{release.countDown();}
            settle();long kimono=TagDraft.load(db,List.of()).names.get("kimono");
            assertNotNull(containing(root,"待应用 0 项"));
            assertEquals(Set.of(sky,original,kimono),store.tagsFor(a.id,false));
            call(activity,"undoBatch");assertNotNull(containing(dialog().getWindow().getDecorView(),"撤销上一批标签标注"));
            String summary=containing(dialog().getWindow().getDecorView(),"本次进入推荐页").getText().toString();assertTrue(summary.contains("蓝天 · 1 张"));assertTrue(summary.contains("kimono · 2 张"));
            action("撤销本批标注");
            assertEquals(Set.of(original),store.tagsFor(a.id,false));assertEquals(Set.of(sky),store.tagsFor(b.id,false));assertNotNull(db.getTag(kimono));
        }
    }
    @Test public void compactIgnoreMenuKeepsTheThumbnailWindowUntilAnActionIsChosen()throws Exception{
        image("a","kimono=240");
        try(var host=open()){
            View root=host.get().findViewById(android.R.id.content);Rows rows=recommendationRows(root);
            row(rows,"发现新特征");row(rows,"kimono · ");AlertDialog preview=dialog();
            assertNotNull(reviewGrid(preview.getWindow().getDecorView()));assertNull(ActivitySmokeTest.text(preview.getWindow().getDecorView(),"预览"));
            assertNull(ActivitySmokeTest.text(preview.getWindow().getDecorView(),"新建标签"));
            assertNull(ActivitySmokeTest.text(preview.getWindow().getDecorView(),"关联标签"));
            assertNotNull(ActivitySmokeTest.text(preview.getWindow().getDecorView(),"核对"));
            description(preview.getWindow().getDecorView(),"关闭核对窗口").performClick();settle();assertFalse(preview.isShowing());assertSame(preview,dialog());
            row(rows,"kimono · ");preview=dialog();action("忽略标签");PopupMenu submenu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals(2,submenu.getMenu().size());submenu.dismiss();settle();assertSame(preview,dialog());assertTrue(preview.isShowing());
            action("忽略标签");org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu().performIdentifierAction(101,0);settle();assertFalse(preview.isShowing());
            assertTrue(store.ignores().isEmpty());assertTrue(store.tagsFor(images.get(0).id,false).isEmpty());assertTrue(java.util.stream.IntStream.range(0,rows.count())
                    .anyMatch(i->"▾ 发现新特征 (0)".equals(rows.textAt(i))));
        }
    }
    @Test public void anotherSelectionsScanIsViewOnlyEvenIfTheTokenChangesAfterBinding()throws Exception{
        image("local","kimono=240");select();
        store.start("matching",spec);
        AssistScanService.running=true;
        AssistScanService.liveToken="matching";
        try(var host=open()){
            Button scan=org.robolectric.util.ReflectionHelpers.getField(host.get(),"scan");
            assertEquals("暂停识别",scan.getText());
            AssistScanService.liveToken="another";
            scan.performClick();
            assertFalse(AssistScanService.pausing);
            assertEquals(ModelTasksActivity.class.getName(),Shadows.shadowOf(host.get())
                    .getNextStartedActivity().getComponent().getClassName());
            call(host.get(),"progress");
            assertEquals("查看运行任务",scan.getText());
        }
    }
    @Test public void cachedPageHidesHardwareHistoryButCurrentProbeRetainsItsReport()throws Exception{
        image("a","kimono=240");select();
        String report="Haruka Base · 同图热身后对照 2 张\nCPU 平均 3.01 秒\nNPU＋CPU 平均 0.30 秒\nGPU＋CPU 平均 0.45 秒\n本次使用 NPU＋CPU";
        store.start("previous",spec);store.finish("previous","DONE","本次新增识别 1 张\n"+report);
        try(var host=open()){
            AssistActivity activity=host.get();View root=activity.findViewById(android.R.id.content);
            Button scan=org.robolectric.util.ReflectionHelpers.getField(activity,"scan");
            TextView status=org.robolectric.util.ReflectionHelpers.getField(activity,"status");
            assertTrue(status.getText().toString().contains("已读取本地识别缓存"));
            assertFalse(status.getText().toString().contains("本次使用"));assertFalse(status.getText().toString().contains("平均 "));
            assertEquals(View.GONE,scan.getVisibility());
            store.start("probe",spec);store.progress("probe",0,0,1);new ModelTasks(db).note("probe",report);
            AssistScanService.running=true;AssistScanService.liveToken="probe";call(activity,"refresh");
            assertTrue(status.getText().toString().contains("同图热身"));assertTrue(status.getText().toString().contains("GPU＋CPU 平均"));
            assertEquals("暂停识别",scan.getText());assertEquals(View.VISIBLE,scan.getVisibility());
            store.finish("probe","DONE","本次新增识别 1 张\n"+report);AssistScanService.running=false;call(activity,"refresh");
            assertTrue(status.getText().toString().contains("CPU 平均"));
            store.start("reuse",spec);store.progress("reuse",0,0,1);new ModelTasks(db).note("reuse","本次使用 NPU＋CPU");
            AssistScanService.running=true;AssistScanService.liveToken="reuse";call(activity,"refresh");
            assertTrue(status.getText().toString().contains("本次使用 NPU＋CPU"));assertFalse(status.getText().toString().contains("平均 "));
            store.finish("reuse","DONE","本次新增识别 1 张\n本次使用 NPU＋CPU");AssistScanService.running=false;call(activity,"refresh");
            assertEquals(View.GONE,scan.getVisibility());
            assertNull(ActivitySmokeTest.text(root,"刷新推荐"));
            assertTrue(status.getText().toString().contains("本次使用 NPU＋CPU"));
            store.start("failed",spec);store.finish("failed","PARTIAL","图片读取失败，可重试\n"+report);call(activity,"refresh");
            assertTrue(status.getText().toString().contains("图片读取失败"));assertFalse(status.getText().toString().contains("平均 "));assertFalse(status.getText().toString().contains("本次使用"));
        }
    }
    @Test public void onlyPendingImagesShowStartOrContinue()throws Exception{
        Models.MediaItem pending=image("pending","kimono=240");
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{pending.id});
        try(var host=open()){
            AssistActivity activity=host.get();
            Button scan=org.robolectric.util.ReflectionHelpers.getField(activity,"scan");
            assertEquals(View.VISIBLE,scan.getVisibility());
            assertEquals("识别这批图片",scan.getText());
            View root=activity.findViewById(android.R.id.content);
            GalleryInteractionTest.layout(root,320,580);
            View introduction=(View)scan.getParent();
            assertEquals(320,introduction.getWidth());
            assertEquals(scan.getLeft(),introduction.getWidth()-scan.getRight());
            assertTrue(scan.getTop()>0);
            assertTrue(scan.getBottom()<=introduction.getHeight());
            scan.performClick();
            assertTrue(Shadows.shadowOf(dialog()).getTitle().toString().startsWith("准备 "));
            dialog().dismiss();

            store.start("paused",spec);store.finish("paused","PAUSED","已暂停");
            ModelTasks.changed(context, ModelTasks.ASSIST);settle();
            assertEquals(View.VISIBLE,scan.getVisibility());
            assertEquals("继续识别",scan.getText());

            db.getWritableDatabase().execSQL("UPDATE media SET date_modified=? WHERE id=?",new Object[]{pending.dateModified,pending.id});
            store.finish("paused","DONE","本次新增识别 1 张");
            ModelTasks.changed(context, ModelTasks.ASSIST);settle();
            assertEquals(View.GONE,scan.getVisibility());
        }
    }
    @Test public void rightColumnsToggleIndependentlyAndRememberBothChoices()throws Exception{
        long mapped=db.createTag("我的蓝天");
        store.link("blue_sky",mapped);
        image("translation","1girl=250","dutch_angle=248","blue_sky=246","remilia_scarlet=254","c.c.=240","dairi=255");
        try(var host=open()){
            View root=host.get().findViewById(android.R.id.content);
            Rows list=recommendationRows(root);
            row(list,"发现新特征");row(list,"角色候选");row(list,"画师候选");
            assertSideText((ViewGroup)recommendationCell(list,"1girl · "),2,"98%");
            MenuItem confidence=settingMenuItem(root,"显示置信度");
            assertEquals(3,confidence.getGroupId());
            assertTrue(confidence.isCheckable());
            assertTrue(confidence.isChecked());
            int role=AssistNavigationTest.indexOf(list,"remilia scarlet · ");
            ViewGroup roleRow=(ViewGroup)list.bind(role,null);
            assertSideText(roleRow,1,null);
            assertSideText(roleRow,2,"100%");
            GalleryInteractionTest.layout(roleRow,360,80);
            assertEquals(360,roleRow.getChildAt(2).getRight());

            MenuItem translation=settingMenuItem(root,"翻译模型标签");
            assertEquals(3,translation.getGroupId());
            assertTrue(translation.isCheckable());
            assertFalse(translation.isChecked());
            toggleSetting(translation);
            assertSame(roleRow,list.bind(role,roleRow));
            assertSideText(roleRow,1,"蕾米莉亚·斯卡雷特");
            assertSideText(roleRow,2,"100%");
            GalleryInteractionTest.layout(roleRow,360,80);
            TextView translated=(TextView)roleRow.getChildAt(1),score=(TextView)roleRow.getChildAt(2);
            assertTrue(translated.getRight()<=score.getLeft());
            assertEquals(360,score.getRight());
            assertTrue(score.getTextSize()<((TextView)roleRow.getChildAt(0)).getTextSize());
            assertNotEquals(translated.getCurrentTextColor(),score.getCurrentTextColor());

            ViewGroup normal=(ViewGroup)recommendationCell(list,"1girl · ");
            TextView title=(TextView)normal.getChildAt(0),reference=(TextView)normal.getChildAt(1);
            assertEquals("1girl · 1/1",title.getText().toString());
            assertEquals("一个女孩",reference.getText().toString());
            assertTrue(reference.getTextSize()<title.getTextSize());
            GalleryInteractionTest.layout(normal,360,80);
            assertTrue(reference.getLeft()>title.getLeft());
            assertSideText(normal,2,"98%");
            assertTrue(reference.getRight()<=normal.getChildAt(2).getLeft());
            assertEquals(360,normal.getChildAt(2).getRight());
            assertNotNull(ActivitySmokeTest.text(recommendationCell(list,"dutch angle · "),"倾斜视角"));
            assertNotNull(ActivitySmokeTest.text(recommendationCell(list,"remilia scarlet · "),"蕾米莉亚·斯卡雷特"));
            assertSideText((ViewGroup)recommendationCell(list,"我的蓝天 · "),2,"96%");
            assertSideText((ViewGroup)recommendationCell(list,"c.c. · "),1,null);
            assertSideText((ViewGroup)recommendationCell(list,"dairi · "),1,null);

            toggleSetting(settingMenuItem(root,"显示置信度"));
            assertSame(roleRow,list.bind(role,roleRow));
            assertSideText(roleRow,1,"蕾米莉亚·斯卡雷特");
            assertSideText(roleRow,2,null);
            GalleryInteractionTest.layout(roleRow,360,80);
            assertEquals(360,translated.getRight());
            assertTrue(recommendationCell(list,"dairi · ") instanceof TextView);
            assertTrue(recommendationCell(list,"我的蓝天 · ") instanceof TextView);
            assertSideText((ViewGroup)recommendationCell(list,"1girl · "),2,null);

            toggleSetting(settingMenuItem(root,"翻译模型标签"));
            View plain=list.bind(role,roleRow);
            assertTrue(plain instanceof TextView);
            assertEquals("remilia scarlet · 1/1",((TextView)plain).getText().toString());
        }
        try(var host=open()){
            View root=host.get().findViewById(android.R.id.content);
            Rows list=recommendationRows(root);
            row(list,"角色候选");
            assertTrue(recommendationCell(list,"remilia scarlet · ") instanceof TextView);
            assertFalse(settingMenuItem(root,"翻译模型标签").isChecked());
            assertFalse(settingMenuItem(root,"显示置信度").isChecked());
            assertFalse(context.getSharedPreferences("assist",0).getBoolean("translateModelTags",true));
            assertFalse(context.getSharedPreferences("assist",0).getBoolean("showConfidence",true));
        }
    }
    @Test public void mappingDisplayChangeRebindsTheActiveTranslationSearchWithoutReloading()throws Exception{
        image("translation","kimono=245");
        try(var host=open()){
            var owner=host.get();
            var original=owner.currentResult();
            View root=owner.findViewById(android.R.id.content);
            assertTrue(description(root,"搜索推荐标签").performClick());
            EditText query=child(root,EditText.class);
            query.setText("和服");
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(90));
            settle();
            assertTrue(owner.filteredRows().isEmpty());
            for(boolean enabled:new boolean[]{true,false,true}){
                host.pause();
                AssistStateHolder.setTranslationEnabled(context,enabled);
                // A display-only mapping visit does not return a mapping change.
                owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_CANCELED,null);
                host.resume();settle();
                assertSame(original,owner.currentResult());
                assertEquals("和服",query.getText().toString());
                assertEquals(enabled,owner.stateHolder().translateModelTags);
                assertEquals(enabled?1:0,owner.filteredRows().size());
                if(enabled){
                    var cell=recommendationCell(recommendationRows(root),"kimono · ");
                    assertNotNull(ActivitySmokeTest.text(cell,"和服"));
                }
            }
        }
    }

    @Test @Config(sdk=34) public void restartedRecommendationsReadSharedDisplaySettingEvenAfterSavingMappings()throws Exception{
        image("translation","kimono=245");
        try(var host=open()){
            var owner=host.get();
            View root=owner.findViewById(android.R.id.content);
            toggleSetting(settingMenuItem(root,"翻译模型标签"));
            assertTrue(AssistStateHolder.translationEnabled(context));
            row(recommendationRows(root),"发现新特征");
            host.pause().stop();
            AssistStateHolder.setTranslationEnabled(context,false);
            host.restart();
            owner.onActivityResult(AssistActivity.MAPPING,Activity.RESULT_OK,null);
            host.resume().visible();settle();
            assertFalse(owner.stateHolder().translateModelTags);
            assertNotNull(owner.stateHolder().translations);
            var cell=recommendationCell(recommendationRows(root),"kimono · ");
            assertNull(ActivitySmokeTest.text(cell,"和服"));
            assertFalse(settingMenuItem(root,"翻译模型标签").isChecked());
        }
    }

    @Test public void quickTitleAndLongPressFollowTheSwitchEvenWithAWarmDictionary()throws Exception{
        image("translation","remilia_scarlet=254");
        try(var host=open()){
            var owner=host.get();
            View home=owner.findViewById(android.R.id.content);
            var row=owner.currentResult().characters.get(0);
            for(boolean enabled:new boolean[]{true,false,true}){
                toggleSetting(settingMenuItem(home,"翻译模型标签"));
                assertNotNull(owner.stateHolder().translations);
                owner.workflow().start("新角色",List.of(row),false);
                settle();
                var page=dialog();
                String title=row.title+(enabled?"  蕾米莉亚·斯卡雷特":"");
                TextView heading=(TextView)containing(page.getWindow().getDecorView(),row.title);
                assertEquals(title,heading.getText().toString());
                assertEquals(title,heading.getContentDescription().toString());
                if(enabled){
                    var spans=(android.text.Spanned)heading.getText();
                    int start=row.title.length()+2;
                    assertTrue(spans.getSpans(start,title.length(),android.text.style.RelativeSizeSpan.class)[0].getSizeChange()<1);
                    assertEquals(owner.getColor(R.color.muted),spans.getSpans(start,title.length(),
                            android.text.style.ForegroundColorSpan.class)[0].getForegroundColor());
                }
                assertTrue(heading.performLongClick());
                assertEquals(title,org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
                assertEquals(row.title,owner.getSystemService(android.content.ClipboardManager.class)
                        .getPrimaryClip().getItemAt(0).getText().toString());
                page.dismiss();settle();
            }
        }
    }
    private static void assertSideText(ViewGroup row,int column,String expected){
        TextView text=(TextView)row.getChildAt(column);
        assertEquals(expected==null?View.GONE:View.VISIBLE,text.getVisibility());
        assertEquals(expected==null?"":expected,text.getText().toString());
    }
    private static MenuItem settingMenuItem(View root,String label){
        description(root,"辅助标注选项").performClick();
        Menu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
        return AssistNavigationTest.item(menu,label);
    }
    private static void toggleSetting(MenuItem item){
        var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
        assertTrue(popup.getMenu().performIdentifierAction(item.getItemId(),0));
        popup.dismiss();settle();
    }
    private static View recommendationCell(Rows list,String label){
        for(int i=1;i<list.count();i++){
            if(list.textAt(i).startsWith(label))
                return list.bind(i,null);
        }
        throw new AssertionError("找不到推荐标签 "+label);
    }
    @Test public void appliesAcrossPagesAndUndoKeepsExistingAndExcludedAnnotations()throws Exception{
        long tag=db.createTag("批量测试");
        var sql=db.getWritableDatabase();
        sql.execSQL("WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1030)"
                +" INSERT INTO media(uri,name) SELECT 'content://annotations/'||n,'photo-'||n FROM seq");
        List<Models.MediaItem> items=db.rawMedia("SELECT * FROM media ORDER BY id",null);
        assertEquals(1030,items.size());
        Models.MediaItem existing=items.get(0),excluded=items.get(511),rejected=items.get(512),changed=items.get(1029);
        db.addTagToMedia(existing.id,tag,"MANUAL",1);
        store.index.exclude(tag,List.of(excluded),false);
        store.reject("cloud",0,List.of(rejected),false);
        sql.execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{changed.id});
        var all=new AssistStore.Confirmation(tag,"cloud","批量测试",items,false);
        var duplicate=new AssistStore.Confirmation(tag,"cloud","批量测试",items.subList(60,640),false);

        assertEquals(List.of(new AssistStore.BatchTag("批量测试",1026,false)),store.summarize(List.of(all,duplicate)));
        assertEquals(1026,store.apply(List.of(all,duplicate),"bulk-review"));
        assertEquals(List.of(new AssistStore.BatchTag("批量测试",1026,false)),store.lastBatch("bulk-review").tags());
        assertEquals(Set.of(tag),store.tagsFor(existing.id,false));
        assertTrue(store.tagsFor(excluded.id,false).isEmpty());
        assertTrue(store.tagsFor(rejected.id,false).isEmpty());
        assertTrue(store.tagsFor(changed.id,false).isEmpty());
        assertEquals(1026,store.undo(store.lastBatch("bulk-review").id(),"bulk-review"));
        assertEquals(Set.of(tag),store.tagsFor(existing.id,false));
        assertTrue(store.tagsFor(items.get(1).id,false).isEmpty());
    }

    @Test public void batchesReadOnlyLiveScoresAndKeepTagExclusions()throws Exception{
        Models.MediaItem a=image("cached","blue_sky=240"),b=image("changed","blue_sky=240");
        long tag=db.createTag("蓝天");
        db.addTagToMedia(a.id,tag,"MANUAL",1);
        store.index.exclude(tag,List.of(a),false);
        store.reject("blue_sky",0,List.of(a),false);
        db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{b.id});

        AssistStore.RecommendationBatch batch=store.recommendationBatch(List.of(a,b));
        assertEquals(Set.of(a.id),batch.scores().keySet());
        assertEquals(Set.of(tag),batch.tags().get(a.id));
        assertEquals(Set.of(tag),batch.excluded().get(a.id));
        assertEquals(Set.of("blue_sky"),batch.rejected().get(a.id));
        assertEquals(List.of(b.id),store.missing(List.of(a.id,b.id)).stream().map(item->item.id).toList());
        assertArrayEquals(new int[]{2,1},store.counts(List.of(a.id,b.id)));

        List<AssistRank.Feature> features=AssistRank.load(context);
        AssistRank.Result ranked=AssistRecommendationCache.recommend(context,store,features,List.of(a,b),()->false);
        assertEquals(1,ranked.indexed);
        assertTrue(ranked.known.isEmpty());
        assertFalse(new File(context.getCacheDir(),"assist-summary-HARUKA.bin").exists());
    }

    @Test public void candidateIndexSurvivesReopeningAndRepairsCorruptPayloads()throws Exception{
        Models.MediaItem item=image("persistent","blue_sky=240","hatsune_miku=229","rating_e=200");
        List<Models.MediaItem> media=List.of(item);
        assertNotNull(store.rankBatch(media,false).candidates().get(item.id));
        byte[] dense=store.score(item.id);
        db.close();
        db=AppDatabase.get(context);
        store=new AssistStore(db);
        List<AssistRank.Feature> features=AssistRank.load(context);
        AssistRank.Result fromIndex=AssistRank.recommend(store,features,media,()->false);
        assertEquals(1,fromIndex.indexed);
        assertNull(store.rankBatch(media,false).scores().get(item.id));

        db.getWritableDatabase().execSQL("UPDATE assist_haruka_scores_candidates SET payload=x'00' WHERE media_id=?",
                new Object[]{item.id});
        AssistRank.Result repaired=AssistRank.recommend(store,features,media,()->false);
        assertEquals(fromIndex.novel.get(0).scores,repaired.novel.get(0).scores);
        assertEquals(fromIndex.characters.get(0).scores,repaired.characters.get(0).scores);
        assertEquals(fromIndex.ratings.get(0).scores,repaired.ratings.get(0).scores);
        assertTrue(store.rankBatch(media,false).candidates().get(item.id).length>1);
        assertArrayEquals(dense,store.score(item.id));
    }

    @Test public void upgradeBackfillsOldScoresAndRejectsAnIndexFromAnOverwrittenScore()throws Exception{
        Models.MediaItem item=image("previousSchema","blue_sky=240");
        List<Models.MediaItem> media=List.of(item);
        byte[] dense=store.score(item.id);
        var sql=db.getWritableDatabase();
        sql.execSQL("DROP TABLE assist_haruka_scores_candidates");
        sql.setVersion(19);
        db.close();
        db=AppDatabase.get(context);
        sql=db.getWritableDatabase();
        store=new AssistStore(db);
        assertEquals(AppDatabase.DB_VERSION,sql.getVersion());
        assertArrayEquals(dense,store.rankBatch(media,false).scores().get(item.id));
        List<AssistRank.Feature> features=AssistRank.load(context);
        AssistRank.Result converted=AssistRank.recommend(store,features,media,()->false);
        assertEquals(Map.of(item.id,240),converted.novel.get(0).scores);
        byte[] oldIndex=store.rankBatch(media,false).candidates().get(item.id);
        assertNotNull(oldIndex);
        assertArrayEquals(dense,store.score(item.id));

        byte[] replacement=AssistStore.pack(new byte[AssistEngine.HARUKA.outputs]);
        sql.execSQL("UPDATE assist_haruka_scores SET scores=? WHERE media_id=?",new Object[]{replacement,item.id});
        store.fillCandidates(List.of(new AssistStore.CandidateUpdate(item.id,dense,oldIndex)));
        assertNull(store.rankBatch(media,false).candidates().get(item.id));
        assertTrue(AssistRank.recommend(store,features,media,()->false).novel.isEmpty());
        assertNotNull(store.rankBatch(media,false).candidates().get(item.id));
    }

    @Test public void sessionScoresKeepCandidatesBelowTheVisibleCutoffForRuleChanges()throws Exception{
        List<AssistRank.Feature> features=AssistRank.load(context);
        List<AssistRank.Feature> possible=features.stream().filter(AssistRank::selectable)
                .limit(AssistRank.LIMIT_PER_IMAGE+1).toList();
        String[] scores=new String[possible.size()];
        for(int i=0;i<scores.length;i++)scores[i]=possible.get(i).key+"="+(235-i);
        image("ranked",scores);
        AssistRank.ScoreMemo memo=new AssistRank.ScoreMemo();
        AssistRecommendationCache.Snapshot before=AssistRecommendationCache.sessionSnapshot(store,images);
        AssistRank.Result first=AssistRecommendationCache.load(context,store,features,images,before,()->false,memo,null).result();
        assertEquals(AssistRank.LIMIT_PER_IMAGE,first.novel.size());
        String replenished=possible.get(possible.size()-1).key();
        assertTrue(first.novel.stream().noneMatch(row->row.feature.key().equals(replenished)));

        AssistRank.Row ignored=first.novel.get(0);
        store.ignore(new AssistStore.Ignore(0,ignored.feature.key(),ignored.title),true);
        AssistRecommendationCache.Snapshot after=AssistRecommendationCache.sessionSnapshot(store,images);
        assertEquals(before.ids(),after.ids());
        assertNotEquals(before.stamp(),after.stamp());
        AssistRank.Result reused=AssistRecommendationCache.load(context,store,features,images,after,()->false,memo,null).result();
        AssistRank.Result fresh=AssistRank.recommend(store,features,images,()->false);
        assertTrue(reused.novel.stream().anyMatch(row->row.feature.key().equals(replenished)));
        assertEquals(fresh.novel.stream().map(row->Map.entry(row.key(),row.scores)).toList(),
                reused.novel.stream().map(row->Map.entry(row.key(),row.scores)).toList());
        assertEquals(fresh.indexed,reused.indexed);
    }

    @Test public void longPressingCandidateAndReviewTitlesCopiesOnlyTheTagName()throws Exception{
        long sky=db.createTag("蓝天");
        store.link("blue_sky",sky);
        image("a","blue_sky=240","kimono=242");
        try(var host=open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"蓝天 · ");
            settle();
            var clipboard=host.get().getSystemService(android.content.ClipboardManager.class);
            assertTrue(description(dialog().getWindow().getDecorView(),"蓝天 · 核对标签").performLongClick());
            assertEquals("蓝天",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            dialog().dismiss();
            row(rows,"发现新特征");
            row(rows,"kimono · ");
            settle();
            assertTrue(description(dialog().getWindow().getDecorView(),"kimono · 推荐图片").performLongClick());
            assertEquals("kimono",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        }
    }

    @Test public void confidenceAndSelectionStayInSeparateCorners()throws Exception{
        image("a","hatsune_miku=245");
        try(var host=open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"角色候选");
            row(rows,"hatsune miku · ");
            Grid grid=reviewGrid(dialog().getWindow().getDecorView());
            AssistThumbnailAdapter.Tile tile=grid.adapter.onCreateViewHolder(grid.view,0);
            grid.adapter.onBindViewHolder(tile,0);
            assertEquals(View.VISIBLE,tile.score.getVisibility());
            assertEquals(Gravity.BOTTOM|Gravity.END,((FrameLayout.LayoutParams)tile.score.getLayoutParams()).gravity);
            assertEquals(Gravity.TOP|Gravity.END,((FrameLayout.LayoutParams)tile.tick.getLayoutParams()).gravity);
        }
    }

    @Test public void largeRankMergesSlicesInTheSameOrderAsSerialPages()throws Exception{
        db.createTag("蓝天");
        List<AssistRank.Feature> features=AssistRank.load(context);
        byte[] raw=new byte[store.engine.outputs];
        Set<String> selected=Set.of("blue_sky","kimono","hatsune_miku","kantoku");
        for(AssistRank.Feature feature:features)if(selected.contains(feature.key))raw[feature.id]=(byte)245;
        byte[] packed=AssistStore.pack(raw),candidate=AssistRank.encodeCandidatesFromRaw(context,store.engine,raw);
        List<Models.MediaItem> library=new ArrayList<>();
        List<AssistStore.CacheEntry> entries=new ArrayList<>();
        var sql=db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        try{
            for(int n=0;n<1030;n++){
                Models.MediaItem item=new Models.MediaItem();
                item.name="rank-"+n;item.uri="content://rank/"+n;item.width=64;item.height=64;
                item.size=100;item.dateModified=10;
                item=db.getMedia(db.upsertMedia(item));
                library.add(item);
                entries.add(new AssistStore.CacheEntry(item,"rank-"+n,packed,candidate));
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        for(boolean stored:store.cacheBatch(entries,"fixtures"))assertTrue(stored);
        AssistRank.Result left=AssistRank.recommend(store,features,library.subList(0,515),()->false);
        AssistRank.Result right=AssistRank.recommend(store,features,library.subList(515,1030),()->false);
        AssistRank.Result joined=AssistRank.recommend(store,features,library,()->false);
        assertEquals(left.indexed+right.indexed,joined.indexed);
        assertEquals(1030,joined.indexed);
        var groups=List.of(joined.known,joined.novel,joined.characters,joined.artists);
        var leftGroups=List.of(left.known,left.novel,left.characters,left.artists);
        var rightGroups=List.of(right.known,right.novel,right.characters,right.artists);
        assertTrue(groups.stream().mapToInt(List::size).sum()>=4);
        for(int i=0;i<groups.size();i++){
            List<AssistRank.Row> complete=groups.get(i),first=leftGroups.get(i),second=rightGroups.get(i);
            List<String> keys=complete.stream().map(AssistRank.Row::key).toList();
            assertEquals(keys,first.stream().map(AssistRank.Row::key).toList());
            assertEquals(keys,second.stream().map(AssistRank.Row::key).toList());
            for(int j=0;j<complete.size();j++){
                List<Map.Entry<Long,Integer>> expected=new ArrayList<>(first.get(j).scores.entrySet());
                expected.addAll(second.get(j).scores.entrySet());
                assertEquals(expected,new ArrayList<>(complete.get(j).scores.entrySet()));
            }
        }
    }

    @Test public void togglingOneThumbnailPublishesOnlyItsSelectionPayload()throws Exception{
        long sky=db.createTag("蓝天");
        store.link("blue_sky",sky);
        image("a","blue_sky=240");
        image("b","blue_sky=230");
        try(var host=open()){
            row(recommendationRows(host.get().findViewById(android.R.id.content)),"蓝天 · ");
            settle();
            Grid grid=reviewGrid(dialog().getWindow().getDecorView());
            List<Integer> changed=new ArrayList<>();
            grid.adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver(){
                @Override public void onChanged(){fail("A selection change must not refresh the whole grid");}
                @Override public void onItemRangeChanged(int positionStart,int itemCount,Object payload){
                    assertNotNull(payload);
                    assertEquals(1,itemCount);
                    changed.add(positionStart);
                }
            });
            assertTrue(grid.tap(1));
            assertNull(Shadows.shadowOf(host.get()).getNextStartedActivityForResult());
            assertEquals(List.of(1),changed);
            assertTrue(grid.bind(0).getContentDescription().toString().contains("已选"));
            assertTrue(grid.bind(1).getContentDescription().toString().contains("未选"));
        }
    }

    @Test public void bookmarksOnlyTakeManualRemovalsAcrossFiltersAndDoNotConfirm()throws Exception{
        long tag=db.createTag("蓝天");store.link("blue_sky",tag);
        var file=new java.io.File(context.getFilesDir(),"review-bookmark.png");
        var high=imageWithUri("high",file.toURI().toString(),"blue_sky=252");
        var low=image("low","blue_sky=190");
        try(var host=open()){
            var owner=host.get();
            var candidate=owner.currentResult().known.stream().filter(r->r.tag==tag).findFirst().orElseThrow();
            owner.workflow().start("推荐标签",List.of(candidate),false);
            settle();
            var panel=dialog().getWindow().getDecorView();
            var grid=reviewGrid(panel);
            var options=description(panel,"核对选项");
            options.performClick();
            var popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertNull(popup.getMenu().findItem(PictureBookmarks.MENU));popup.dismiss();
            assertTrue(grid.tap(grid.idAt(0)==high.id?0:1));
            AssistQuickVisualTest.filterBy(description(panel,"筛选"),"低于 80%","高分优先");
            assertEquals(1,grid.count());assertEquals(low.id,grid.idAt(0));
            options.performClick();settle();
            popup=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            var entry=popup.getMenu().findItem(PictureBookmarks.MENU);
            assertNotNull(entry);
            assertTrue(entry.getTitle().toString().contains("含筛选外 1 张"));
            assertTrue(popup.getMenu().performIdentifierAction(entry.getItemId(),0));
            TaskUi.quickWriteWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            settle();
            assertEquals(List.of(high.id),PictureBookmarks.query().ids(db));
            assertNotNull(containing(panel,"已选 1 / 2"));
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertTrue(db.getTagsForMedia(high.id).isEmpty());
        }
    }
    @Test public void filteredViewerPreservesHiddenChecksAndUsesExactDisplayOrder()throws Exception{
        long tag=db.createTag("蓝天");store.link("blue_sky",tag);
        var first=image("high","blue_sky=252");
        var low=image("low","blue_sky=190");
        var middle=image("middle","blue_sky=203");
        try(var host=open()){
            var owner=host.get();
            var candidate=owner.currentResult().known.stream().filter(r->r.tag==tag).findFirst().orElseThrow();
            owner.workflow().start("推荐标签",List.of(candidate),false);
            settle();
            var panel=dialog().getWindow().getDecorView();
            Grid grid=reviewGrid(panel);
            assertEquals(3,grid.count());
            assertTrue(description(panel,"筛选").performClick());
            settle();action("仅未选");action("取消");
            assertEquals(3,grid.count());
            AssistQuickVisualTest.filterBy(description(panel,"筛选"),"低于 80%","高分优先");
            assertEquals(2,grid.count());
            assertEquals(middle.id,grid.idAt(0));
            assertTrue(grid.hold(0));
            var started=Shadows.shadowOf(owner).getNextStartedActivityForResult();
            assertNotNull(started);
            assertEquals(List.of(middle.id,low.id),SelectionStore.read(owner,started.intent.getStringExtra("selection")));
            var all=SelectionStore.read(owner,started.intent.getStringExtra(ViewerActivity.REVIEW_SELECTION));
            assertEquals(Set.of(first.id,middle.id,low.id),Set.copyOf(all));
            owner.onActivityResult(AssistActivity.REVIEW_VIEWER,Activity.RESULT_OK,
                    new Intent().putExtra(ViewerActivity.REVIEW_SELECTION,SelectionStore.save(owner,List.of(low.id,first.id))));
            settle();
            assertNotNull(containing(panel,"已选 2 / 3"));
            assertTrue(containing(panel,"并继续").performClick());settle();
            var kept=owner.stateHolder().staged.get(candidate.key()).images;
            assertEquals(Set.of(low.id,first.id),Set.copyOf(kept.stream().map(m->m.id).toList()));
        }
    }

    @Test public void manualSupplementSurvivesSkipAndOrdinaryReview()throws Exception{
        long tag=db.createTag("蓝天");store.link("blue_sky",tag);
        image("hit","blue_sky=251");
        var other=image("miss","kimono=248");
        try(var host=open()){
            var owner=host.get();
            var candidate=owner.currentResult().known.stream().filter(r->r.tag==tag).findFirst().orElseThrow();
            owner.workflow().start("推荐标签",List.of(candidate),false);
            settle();
            var grid=reviewGrid(dialog().getWindow().getDecorView());
            action("查看其余图片");
            assertEquals(2,grid.count());
            assertTrue(grid.tap(1));
            action("下一项");
            assertTrue(owner.stateHolder().staged.isEmpty());
            row(recommendationRows(owner.findViewById(android.R.id.content)),"蓝天 · ");settle();
            var reopened=reviewGrid(dialog().getWindow().getDecorView());
            assertEquals(2,reopened.count());
            assertEquals(other.id,reopened.idAt(1));
            assertTrue(reopened.bind(1).getContentDescription().toString().contains("已选"));
            action("加入本批");
            assertEquals(2,owner.stateHolder().staged.get(candidate.key()).images.size());
        }
    }

    @Test public void existingTagAloneCannotMasqueradeAsANewConfirmation()throws Exception{
        long tag=db.createTag("蓝天");store.link("blue_sky",tag);
        var first=image("hit","blue_sky=252");
        var existing=image("old","kimono=251");
        db.addTagToMedia(existing.id,tag,"MANUAL",1);
        try(var host=open()){
            var owner=host.get();
            var candidate=owner.currentResult().known.stream().filter(r->r.tag==tag).findFirst().orElseThrow();
            owner.workflow().shortcut(candidate);settle();
            assertEquals(first.id,owner.stateHolder().staged.get(candidate.key()).images.get(0).id);
            owner.workflow().edit(candidate.key());settle();
            var grid=reviewGrid(dialog().getWindow().getDecorView());
            action("查看其余图片");
            assertEquals(2,grid.count());
            grid.tap(1);grid.tap(0);
            assertNotNull(containing(dialog().getWindow().getDecorView(),"本批 0 张"));
            action("移出本批");
            assertTrue(owner.stateHolder().staged.isEmpty());
            assertFalse(store.tagsFor(existing.id,false).isEmpty());
        }
    }

    @Test public void reviewLoadsUnmatchedImagesOnlyOnDemandAndRetainsThemWhenReopened()throws Exception{
        long sky=db.createTag("蓝天");
        store.link("blue_sky",sky);
        image("hit","blue_sky=240");
        image("other","kimono=240");
        try(var host=open()){
            Rows rows=recommendationRows(host.get().findViewById(android.R.id.content));
            row(rows,"蓝天 · ");
            settle();
            Grid grid=reviewGrid(dialog().getWindow().getDecorView());
            assertEquals(1,grid.count());
            View panel=dialog().getWindow().getDecorView();
            View more=ActivitySmokeTest.text(panel,"查看其余图片");
            assertNotNull(more);
            action("查看其余图片");
            assertEquals(2,grid.count());
            AssistQuickVisualTest.filterBy(ActivitySmokeTest.text(panel,"筛选"),"仅已选");
            assertEquals(1,grid.count());
            assertNotNull(containing(panel,"当前显示 1 张"));
            assertTrue(grid.tap(0));
            assertEquals(0,grid.count());
            assertNotNull(containing(panel,"当前显示 0 张"));
            AssistQuickVisualTest.filterBy(description(panel,"筛选"),"重置");
            action("全选");
            action("加入本批");
            assertNotNull(host.get().state.staged.values().stream().filter(c->c.images.size()==2).findFirst().orElse(null));
            ActivitySmokeTest.text(host.get().findViewById(android.R.id.content),"已核对").performClick();settle();
            row(rows,"蓝天 · ");
            settle();
            assertEquals(2,reviewGrid(dialog().getWindow().getDecorView()).count());
        }
    }

    @Test public void bulkTagsUpdateTheRecommendationRevisionOnce()throws Exception{
        Models.MediaItem item=image("bulk","blue_sky=240");
        long first=db.createTag("批量一"),second=db.createTag("批量二");
        var sql=db.getWritableDatabase();
        sql.execSQL("CREATE TABLE rank_revision_probe(hits INTEGER)");
        sql.execSQL("INSERT INTO rank_revision_probe VALUES (0)");
        sql.execSQL("CREATE TRIGGER count_revision_updates AFTER UPDATE ON assist_rank_revision BEGIN"
                +" UPDATE rank_revision_probe SET hits=hits+1; END");
        BulkMetadataEdit.tags(db,List.of(item.id),List.of(first,second),List.of(),null);
        try(var count=sql.rawQuery("SELECT hits FROM rank_revision_probe",null)){
            assertTrue(count.moveToFirst());
            assertEquals(1,count.getInt(0));
        }
        assertEquals(Set.of(first,second),store.tagsFor(item.id,false));
    }

    @Test @Config(sdk=34) public void compactSummarySupportsMoreThanTwoAndAHalfMillionScores()throws Exception{
        List<AssistRank.Feature> vocabulary=AssistRank.load(context);
        List<AssistRank.Feature> general=vocabulary.stream().filter(AssistRank::selectable).limit(26).toList();
        AssistRank.Result result=new AssistRank.Result();
        result.indexed=100_000;
        long firstId=10_000_000_000L,step=11_111L;
        for(AssistRank.Feature feature:general){
            AssistRank.Row row=new AssistRank.Row(0,feature,feature.label);
            for(int i=0;i<result.indexed;i++)row.add(firstId+i*step,280);
            result.novel.add(row);
        }
        File file=new File(context.getCacheDir(),"dense-summary-test");
        Class<?> cache=AssistRecommendationCache.class;
        var write=cache.getDeclaredMethod("write",File.class,AssistEngine.class,
                String.class,String.class,AssistRank.Result.class);
        write.setAccessible(true);
        assertEquals(true,write.invoke(null,file,AssistEngine.HARUKA,"stamp","images",result));
        assertTrue(file.length()>0&&file.length()<12*1024*1024);

        var read=cache.getDeclaredMethod("read",File.class,AssistEngine.class,
                String.class,String.class,List.class,int.class);
        read.setAccessible(true);
        AssistRank.Result restored=(AssistRank.Result)read.invoke(null,file,AssistEngine.HARUKA,
                "stamp","images",vocabulary,result.indexed);
        assertNotNull(restored);
        assertEquals(result.indexed,restored.indexed);
        assertEquals(result.novel.size(),restored.novel.size());
        long lastId=firstId+(result.indexed-1L)*step;
        for(AssistRank.Row row:restored.novel){
            assertEquals(result.indexed,row.scores.size());
            assertEquals(Integer.valueOf(280),row.scores.get(lastId));
            assertEquals(-1,row.scores.rawScore(lastId));
            assertEquals(-1d,row.scores.rawMean(),0d);
        }
    }

    @Test public void largeSummaryReopensFromDiskAndUpdatesAfterTheLibraryChanges()throws Exception{
        Models.MediaItem a=image("first-page","blue_sky=240","hatsune_miku=229","rating_e=200");
        long sky=db.createTag("蓝天");
        store.link("blue_sky",sky);
        var sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(int i=0;i<520;i++){
                android.content.ContentValues row=new android.content.ContentValues();
                row.put("uri","content://test/uncached/"+i);
                row.put("name","uncached-"+i);
                long id=sql.insertOrThrow("media",null,row);
                Models.MediaItem item=new Models.MediaItem();item.id=id;images.add(item);
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        Models.MediaItem last=image("last-page","blue_sky=200","rating_s=153");
        List<AssistRank.Feature> features=AssistRank.load(context);
        AssistRank.Result cold=AssistRecommendationCache.recommend(context,store,features,images,()->false);
        assertEquals(2,cold.indexed);
        assertEquals(Map.of(a.id,240,last.id,200),cold.known.get(0).scores);
        assertTrue(new File(context.getCacheDir(),"assist-summary-HARUKA.bin").length()>0);

        java.util.concurrent.atomic.AtomicInteger checks=new java.util.concurrent.atomic.AtomicInteger();
        AssistRank.Result warm=AssistRecommendationCache.recommend(context,store,features,images,()->{
            checks.incrementAndGet();return false;
        });
        assertTrue("Cache hit should not re-rank images",checks.get()<=2);
        assertEquals(cold.indexed,warm.indexed);
        assertEquals(cold.known.get(0).scores,warm.known.get(0).scores);
        assertSame(cold.characters.get(0).feature,warm.characters.get(0).feature);
        assertEquals(List.of("R15","R18"),warm.ratings.stream().map(row->row.title).toList());
        assertSame(AssistRank.R15,warm.ratings.get(0).feature);
        assertEquals(Map.of(last.id,153),warm.ratings.get(0).scores);
        assertSame(cold.ratings.get(1).feature,warm.ratings.get(1).feature);

        String stamp=AssistRecommendationCache.revision(sql);
        List<Models.MediaItem> reordered=new ArrayList<>(images);
        Collections.reverse(reordered);
        Models.MediaItem outside=image("unrelated","blue_sky=230");
        images.remove(outside);
        assertEquals(stamp,AssistRecommendationCache.revision(sql));
        checks.set(0);
        AssistRank.Result same=AssistRecommendationCache.recommend(context,store,features,reordered,()->{
            checks.incrementAndGet();return false;
        });
        assertTrue("Reordering or caching an unrelated image should preserve the summary",checks.get()<=2);
        assertEquals(warm.known.get(0).scores,same.known.get(0).scores);

        db.addTagToMedia(a.id,sky,"MANUAL",1);
        assertNotEquals(stamp,AssistRecommendationCache.revision(sql));
        AssistRank.Result changed=AssistRecommendationCache.recommend(context,store,features,images,()->false);
        assertEquals(Set.of(last.id),changed.known.get(0).scores.keySet());

        sql.execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{last.id});
        AssistRank.Result stale=AssistRecommendationCache.recommend(context,store,features,images,()->false);
        assertEquals(1,stale.indexed);
        assertTrue(stale.known.isEmpty());
        try(var host=open()){
            AssistActivity activity=host.get();
            AssistRank.Result displayed=org.robolectric.util.ReflectionHelpers.getField(activity,"result");
            call(activity,"refresh");
            assertSame(displayed,org.robolectric.util.ReflectionHelpers.getField(activity,"result"));
            store.ignore(new AssistStore.Ignore(sky,null,"蓝天"),true);
            call(activity,"refresh");
            assertNotSame(displayed,org.robolectric.util.ReflectionHelpers.getField(activity,"result"));
        }
    }

    @Test public void readFailureShowsRetryBesideTheErrorAndKeepsTaskViewAvailable()throws Exception{
        image("read-error","kimono=240");select();
        var sql=db.getWritableDatabase();
        sql.execSQL("ALTER TABLE assist_haruka_scores RENAME TO temporarily_unavailable_scores");
        try(var host=open()){
            AssistActivity activity=host.get();
            View root=activity.findViewById(android.R.id.content);
            Button scan=org.robolectric.util.ReflectionHelpers.getField(activity,"scan");
            Button retry=org.robolectric.util.ReflectionHelpers.getField(activity,"retry");
            TextView error=org.robolectric.util.ReflectionHelpers.getField(activity,"status");
            assertTrue(error.getText().toString().contains("读取推荐失败"));
            assertSame(error.getParent(),retry.getParent());
            assertEquals(View.VISIBLE,retry.getVisibility());
            assertEquals(View.GONE,scan.getVisibility());

            AssistScanService.running=true;
            call(activity,"progress");
            assertTrue(error.getText().toString().contains("读取推荐失败"));
            assertEquals("查看运行任务",scan.getText());
            assertEquals(View.VISIBLE,scan.getVisibility());

            AssistScanService.running=false;
            sql.execSQL("ALTER TABLE temporarily_unavailable_scores RENAME TO assist_haruka_scores");
            assertTrue(retry.performClick());
            assertFalse(retry.isEnabled());
            settle();
            assertEquals(View.GONE,retry.getVisibility());
            assertEquals(View.GONE,scan.getVisibility());
            assertTrue(error.getText().toString().contains("已读取本地识别缓存"));
        }
    }
    @Test public void summaryMergesAliasesAndUndoRejectsAChangedBatch()throws Exception{
        long sky=db.createTag("蓝天"),extra=db.createTag("其他");store.link("blue_sky",sky);Models.MediaItem a=image("a","blue_sky=240","sky=240"),b=image("b","blue_sky=240","sky=240");
        db.addTagToMedia(b.id,sky,"MANUAL",1);
        try(var host=open()){
            View root=host.get().findViewById(android.R.id.content);Rows rows=recommendationRows(root);
            row(rows,"蓝天 · ");settle();action("加入本批");
            row(rows,"发现新特征");row(rows,"sky · ");
            var alias=reviewCandidate();
            action("新建标签");
            child(dialog().getWindow().getDecorView(),EditText.class).setText("蓝天");
            dialog().getButton(-1).performClick();
            settle();
            assertEquals("已有同名标签",Shadows.shadowOf(dialog()).getTitle());
            assertTrue(dialog().getButton(-1).performClick());
            assertTrue(ActivitySmokeTest.text(awaitLinkedReview(alias,"加入本批"),"加入本批").performClick());
            settle();
            assertNotNull(containing(root,"待应用 1 项"));description(root,"应用已确认标签").performClick();settle();
            assertEquals("应用 1 项标签",Shadows.shadowOf(dialog()).getTitle());assertTrue(message().contains("蓝天 · 1 张"));assertFalse(message().contains("新增 · 蓝天"));assertTrue(message().contains("新增 1 条关联"));dialog().getButton(-2).performClick();
        }
        List<AssistStore.Confirmation> choices=List.of(new AssistStore.Confirmation(sky,null,"蓝天",List.of(a,b)),new AssistStore.Confirmation(0,"blue_sky","蓝天",List.of(a)));
        assertEquals(List.of(new AssistStore.BatchTag("蓝天",1,false)),store.summarize(choices));
        assertEquals(1,store.apply(choices));AssistStore.BatchSummary first=store.lastBatch();
        assertEquals(List.of(new AssistStore.BatchTag("蓝天",1,false)),first.tags());
        assertEquals(1,store.apply(List.of(new AssistStore.Confirmation(extra,null,"其他",List.of(a)))));
        assertThrows(IllegalStateException.class,()->store.undo(first.id()));assertEquals(Set.of(sky,extra),store.tagsFor(a.id,false));
    }
}
