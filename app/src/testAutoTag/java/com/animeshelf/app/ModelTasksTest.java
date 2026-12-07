package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.view.View;
import java.io.File;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class ModelTasksTest {
    Context context;AppDatabase db;ModelTasks tasks;
    @Before public void setup()throws Exception{
        new ActivitySmokeTest().setup();context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);tasks=new ModelTasks(db);
    }
    @After public void clearService(){AssistScanService.liveToken=null;AssistScanService.running=false;AssistScanService.pausing=false;}
    @Test public void harukaSelectionAndBackendDiagnosticsSurviveProgressAndRetry(){
        String spec=AssistEngine.HARUKA.request("selection:haruka-batch");
        tasks.start(ModelTasks.RECOGNITION,"haruka",spec);assertTrue(tasks.usesSelection("haruka-batch"));
        tasks.note("haruka","Haruka · NPU＋CPU 平均 0.50 秒");tasks.progress("haruka",4,0,20);
        assertEquals("Haruka · NPU＋CPU 平均 0.50 秒",tasks.attempt(ModelTasks.RECOGNITION,"haruka").message);
        tasks.finish("haruka","PAUSED","已暂停\nHaruka · NPU＋CPU 平均 0.50 秒");
        tasks.note("haruka","旧回调不得覆盖");assertTrue(tasks.attempt(ModelTasks.RECOGNITION,"haruka").message.contains("0.50 秒"));
        tasks.start(ModelTasks.RECOGNITION,"haruka-next",spec);assertTrue(tasks.usesSelection("haruka-batch"));
    }
    @Test public void interruptedAndPartialTasksStayInHistoryAcrossOtherBatchesAndRetry(){
        String first=ModelTasks.RECOGNITION,visual=ModelTasks.VISUAL;
        tasks.start(first,"a",AssistEngine.HARUKA.request("selection:a"));long id=tasks.attempt(first,"a").id;
        tasks.progress("a",3,0,12);tasks.pause("a");tasks.finish("a","PAUSED","已暂停");
        tasks.start(first,"b","pixai:selection:b");tasks.progress("b",1,0,6);
        tasks.start(visual,"c","{}");tasks.progress("c",4,1,5);tasks.finish("c","PARTIAL","有 1 张失败");
        db.close();assertEquals(3,tasks.count());assertEquals(3,tasks.get(id).done);
        assertEquals("INTERRUPTED",tasks.attempt(first,"b").state);
        tasks.start(first,"a2",AssistEngine.HARUKA.request("selection:a"));assertEquals(id,tasks.attempt(first,"a2").id);
        tasks.progress("a",12,0,12);assertEquals(0,tasks.get(id).done);
        tasks.progress("a2",12,0,12);tasks.finish("a2","DONE","完成");assertEquals(2,tasks.count());
        assertEquals(3,tasks.list(false,0,20).size());assertEquals(2,tasks.list(true,0,20).size());
        assertFalse(tasks.delete(tasks.get(id),"a2"));assertTrue(tasks.delete(tasks.attempt(visual,"c"),null));assertEquals(1,tasks.count());
    }
    @Test public void upgradeKeepsOldCheckpointsAndSelectionSurvivesCacheEviction()throws Exception{
        String key=SelectionStore.save(context,List.of(13L,27L));SelectionStore.keepForModelTask(context,key);
        assertTrue(new File(new File(context.getCacheDir(),"selections"),key).delete());assertEquals(List.of(13L,27L),SelectionStore.read(context,key));
        db.getWritableDatabase().execSQL("CREATE TABLE assist_scan(slot INTEGER,token TEXT,scope TEXT,state TEXT,done INTEGER,failed INTEGER,total INTEGER,message TEXT)");
        db.getWritableDatabase().execSQL("INSERT INTO assist_scan VALUES(1,'old',?,'RUNNING',2,0,8,'')",new Object[]{AssistEngine.HARUKA.request("selection:"+key)});
        db.close();AutoTagStore.Scan migrated=tasks.attempt(ModelTasks.RECOGNITION,"old");
        assertEquals("INTERRUPTED",migrated.state);assertEquals(2,migrated.done);assertEquals(8,migrated.total);assertTrue(tasks.usesSelection(key));
        db.close();assertEquals(1,tasks.list(false,0,20).size());
        assertTrue(tasks.delete(migrated,null));assertFalse(tasks.usesSelection(key));SelectionStore.releaseModelTask(context,key);
        assertThrows(java.io.IOException.class,()->SelectionStore.read(context,key));
    }
    @Test public void clearingCompletedTasksKeepsUnfinishedHistoryAndTheirSelections()throws Exception{
        String key=SelectionStore.save(context,List.of(19L));
        SelectionStore.keepForModelTask(context,key);
        String scope="selection:"+key;
        tasks.start(ModelTasks.RECOGNITION,"done",AssistEngine.HARUKA.request(scope));
        tasks.finish("done","DONE","完成");
        tasks.start(ModelTasks.VISUAL,"completed-visual","{}");
        tasks.finish("completed-visual","DONE","完成");
        tasks.start(ModelTasks.IMAGE_SEARCH,"partial","{}");
        tasks.finish("partial","PARTIAL","有未索引图片");
        tasks.start(ModelTasks.RECOGNITION,"live",AssistEngine.PIXAI.request(scope));
        assertTrue(new File(new File(context.getCacheDir(),"selections"),key).delete());
        try(var host=Robolectric.buildActivity(ModelTasksActivity.class).setup()){
            ArrayList<View> buttons=new ArrayList<>();
            host.get().findViewById(android.R.id.content).findViewsWithText(buttons,"更多选项",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1,buttons.size());assertTrue(buttons.get(0).performClick());
            var menu=ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertEquals("删除所有完成任务记录",menu.getItem(0).getTitle());
            assertTrue(menu.performIdentifierAction(menu.getItem(0).getItemId(),0));
            assertNotNull(tasks.attempt(ModelTasks.RECOGNITION,"done"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();
        }
        assertNull(tasks.attempt(ModelTasks.RECOGNITION,"done"));
        assertNull(tasks.attempt(ModelTasks.VISUAL,"completed-visual"));
        assertEquals("PARTIAL",tasks.attempt(ModelTasks.IMAGE_SEARCH,"partial").state);
        assertEquals("RUNNING",tasks.attempt(ModelTasks.RECOGNITION,"live").state);
        assertEquals(List.of(19L),SelectionStore.read(context,key));
        tasks.finish("live","DONE","完成");
        assertEquals(1,tasks.deleteCompleted(context));
        assertThrows(java.io.IOException.class,()->SelectionStore.read(context,key));
    }
    @Test public void navigationBadgeUpdatesAndTaskPageCanPauseOrReturnToTheOriginalModel()throws Exception{
        String key=SelectionStore.save(context,List.of(13L));String spec=AssistEngine.PIXAI.request("selection:"+key);
        tasks.start(ModelTasks.VISUAL,"done","{}");tasks.finish("done","DONE","已完成");
        tasks.start(ModelTasks.RECOGNITION,"live",spec);tasks.progress("live",3,0,8);
        AssistScanService.running=true;AssistScanService.liveToken="live";
        try(var main=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=main.get();a.findViewById(R.id.btnNavigation).performClick();ActivitySmokeTest.drain();
            Dialog drawer=ShadowDialog.getLatestDialog();View tile=drawer.findViewById(R.id.navigationModelTasks);
            assertEquals("模型任务，1 项未完成",tile.getContentDescription());
            tasks.finish("live","PARTIAL","还有图片需要处理");AutoTagScanService.changed(a);settle();
            assertEquals("模型任务，1 项未完成",tile.getContentDescription());
            tasks.start(ModelTasks.RECOGNITION,"live2",spec);tasks.progress("live2",3,0,8);AssistScanService.liveToken="live2";
            tile.performClick();assertEquals(ModelTasksActivity.class.getName(),Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
        }
        try(var host=Robolectric.buildActivity(ModelTasksActivity.class).setup()){
            ModelTasksActivity a=host.get();View root=a.findViewById(android.R.id.content);settle();
            ArrayList<View> moreButtons=new ArrayList<>();
            root.findViewsWithText(moreButtons,"更多选项",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1,moreButtons.size());
            assertEquals(View.VISIBLE,moreButtons.get(0).getVisibility());
            click(root,AssistEngine.PIXAI.title);settle();
            assertEquals("Detail view must hide home overflow menu",View.GONE,moreButtons.get(0).getVisibility());
            click(root,"暂停任务");assertTrue(AssistScanService.pausing);
            click(root,"打开结果");Intent result=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(AssistActivity.class.getName(),result.getComponent().getClassName());assertEquals(key,result.getStringExtra("selection"));
            assertEquals(spec,result.getStringExtra("taskModel"));assertTrue(result.getBooleanExtra("autoStarted",false));
            tasks.finish("live2","PAUSED","已暂停");AssistScanService.liveToken=null;AssistScanService.running=false;
            host.pause().resume();settle();assertNotNull(ActivitySmokeTest.text(root,"继续任务"));
            click(root,"继续任务");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            settle();Intent retry=Shadows.shadowOf((Application)context).getNextStartedService();
            assertNotNull(retry);assertEquals(AssistScanService.class.getName(),retry.getComponent().getClassName());assertEquals(spec,retry.getStringExtra("spec"));
            click(root,"删除任务");ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();settle();
            assertEquals(0,tasks.count());assertEquals(1,tasks.list(false,0,20).size());
        }
    }
    private static void settle(){Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();ActivitySmokeTest.drain();ActivitySmokeTest.drain();}
    private static void click(View root,String title){
        View view=ActivitySmokeTest.text(root,title);assertNotNull(title,view);
        while(!view.isClickable()&&view.getParent() instanceof View parent)view=parent;
        assertTrue(title,view.performClick());
    }
}
