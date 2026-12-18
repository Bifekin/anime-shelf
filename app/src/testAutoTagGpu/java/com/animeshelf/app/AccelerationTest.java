package com.animeshelf.app;

import android.content.*;
import com.animeshelf.app.accel.AccelerationPolicy;
import com.animeshelf.app.accel.AcceleratorService;
import com.animeshelf.app.accel.HarukaGraph;
import com.animeshelf.app.accel.QnnProfile;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AccelerationTest {
    Context context;
    @Before public void setup(){context=RuntimeEnvironment.getApplication();context.getSharedPreferences("haruka_acceleration",0).edit().clear().commit();}
    @Test public void emptyOrCorruptScoresCannotQualifyAsHardwareSuccess(){
        assertFalse(AccelerationPolicy.comparable(null,null));
        assertFalse(AccelerationPolicy.comparable(new byte[]{1,2},new byte[]{1,2}));
        byte[] a=new byte[AssistEngine.HARUKA.outputs];a[3]=(byte)220;a[9]=(byte)180;
        byte[] b=a.clone();b[3]=(byte)218;
        assertTrue(AccelerationPolicy.comparable(AssistStore.pack(a),AssistStore.pack(b)));
        b[3]=(byte)120;assertFalse(AccelerationPolicy.comparable(AssistStore.pack(a),AssistStore.pack(b)));
    }
    @Test public void overflowAndNanMustNotBecomeAReusableEmptyRecommendation()throws Exception{
        float[] logits=new float[AssistEngine.HARUKA.outputs];logits[5]=Float.NaN;
        assertThrows(IOException.class,()->AssistModel.packScores(AssistEngine.HARUKA,logits));
        logits[5]=Float.POSITIVE_INFINITY;assertThrows(IOException.class,()->AssistModel.packScores(AssistEngine.HARUKA,logits));
        logits[5]=0;assertNotNull(AssistStore.unpack(AssistModel.packScores(AssistEngine.HARUKA,logits),AssistEngine.HARUKA.outputs));
    }
    @Test public void widespreadVisibleProbabilityDriftIsRejectedEvenWithTinyMeanError(){
        byte[] a=new byte[AssistEngine.HARUKA.outputs];Arrays.fill(a,0,20,(byte)100);
        byte[] b=a.clone();Arrays.fill(b,0,20,(byte)115);
        assertFalse(AccelerationPolicy.comparable(AssistStore.pack(a),AssistStore.pack(b)));
    }
    @Test public void autoRequiresMeasuredImprovementInsteadOfDeviceName(){
        assertFalse(AccelerationPolicy.faster(0,1));assertFalse(AccelerationPolicy.faster(100,0));
        assertFalse(AccelerationPolicy.faster(1000,950));assertFalse(AccelerationPolicy.faster(1000,900));
        assertTrue(AccelerationPolicy.faster(1000,899));
    }
    @Test public void nativeLibraryLoadAndSessionEventsDoNotProveDelegation()throws Exception{
        assertFalse(QnnProfile.used(new StringReader("[{\"cat\":\"Session\",\"dur\":25,\"args\":{\"provider\":\"QNNExecutionProvider\"}}]")));
        assertFalse(QnnProfile.used(new StringReader("[{\"cat\":\"Node\",\"dur\":25,\"args\":{\"provider\":\"CPUExecutionProvider\"}}]")));
        assertTrue(QnnProfile.used(new StringReader("[{\"args\":{\"provider\":\"QNNExecutionProvider\",\"nested\":[1,2]},\"cat\":\"Node\",\"dur\":25}]")));
        assertFalse(QnnProfile.used(new StringReader("[{\"cat\":\"Node\",\"dur\":0,\"args\":{\"provider\":\"QNNExecutionProvider\"}}]")));
    }
    @Test public void smallBatchesReuseValidatedHardwareButNeverStartAComparison(){
        AccelerationPolicy policy=new AccelerationPolicy(context);
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(8,true,false,false));
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(255,true,false,false));
        assertEquals(AccelerationPolicy.Route.COMPARE,policy.route(256,true,false,false));
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(10_000,false,false,false));
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(10_000,true,true,false));
        policy.save("NPU","verified");
        assertEquals(AccelerationPolicy.Route.NPU,policy.route(1,true,false,true));
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(1,true,false,false));
        assertEquals(AccelerationPolicy.Route.CPU,policy.route(999,true,true,true));
        assertEquals("NPU",policy.saved());
        policy.prefs.edit().putInt("mode",2).commit();
        AccelerationPolicy gpu=new AccelerationPolicy(context);
        assertEquals(AccelerationPolicy.Route.CPU,gpu.route(999,true,false,false));
        gpu.save("GPU","manual");
        assertEquals(AccelerationPolicy.Route.GPU,gpu.route(2,true,false,true));
        gpu.prefs.edit().putInt("mode",3).commit();
        assertEquals(AccelerationPolicy.Route.CPU,new AccelerationPolicy(context).route(999,true,false,true));
    }
    @Test public void manualBenchmarkRequiresACompatibleDeviceAndInstalledModel(){
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var activity=host.get();Ui.prepare(activity);
            AccelerationPolicy policy=new AccelerationPolicy(context);
            policy.save("CPU","previous");
            AccelerationPolicy.show(activity);
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            var button=dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL);
            assertEquals("立即测速",button.getText().toString());
            assertTrue(button.performClick());
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(TagInference.benchmarkRunning());
            assertEquals("CPU",policy.saved());
            assertEquals("previous",policy.summary());
            assertNull(Shadows.shadowOf((android.app.Application)context).getNextStartedService());
        }
    }
    @Test public void interruptedProbeIsDurableAndDoesNotAffectOtherModes(){
        AccelerationPolicy p=new AccelerationPolicy(context);p.begin("NPU");
        AccelerationPolicy next=new AccelerationPolicy(context);assertEquals("NPU",next.pending());
        next.block(next.pending());assertNull(next.pending());assertTrue(new AccelerationPolicy(context).blocked("NPU"));
        p.prefs.edit().putInt("mode",2).commit();AccelerationPolicy gpu=new AccelerationPolicy(context);
        assertFalse(gpu.blocked("NPU"));assertEquals(List.of("GPU"),gpu.order());
        gpu.save("GPU","same-image measured 0.4s");assertEquals("GPU",new AccelerationPolicy(context).saved());
        assertEquals("same-image measured 0.4s",new AccelerationPolicy(context).summary());
    }
    @Test public void selectingHardwareAndReadingDiagnosticsDoesNotStartAScan(){
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup()){
            var a=host.get();Ui.prepare(a);AccelerationPolicy.show(a);
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            dialog.getListView().performItemClick(null,1,1);assertEquals(1,new AccelerationPolicy(a).mode);
            AccelerationPolicy.show(a);dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            var detail=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("Haruka 加速诊断",Shadows.shadowOf(detail).getTitle());
            assertNull(Shadows.shadowOf((android.app.Application)context).getNextStartedService());
        }
    }
    @Test public void freshModelTasksAndAssistMenuOpenHardwareSettings()throws Exception{
        var service = context.getPackageManager().getServiceInfo(new android.content.ComponentName(
                context, com.animeshelf.app.accel.AcceleratorService.class), 0);
        assertFalse(service.exported);
        assertTrue(service.processName.endsWith(":accelerator"));
        new ActivitySmokeTest().setup();
        assertFalse(AssistModel.installed(context,AssistEngine.HARUKA));
        try(var host=Robolectric.buildActivity(ModelTasksActivity.class).setup()){
            ActivitySmokeTest.drain();
            android.view.View label=ActivitySmokeTest.text(host.get().findViewById(android.R.id.content),"Haruka 加速设置");
            assertNotNull(label);
            while(!label.isClickable()&&label.getParent() instanceof android.view.View parent)label=parent;
            assertTrue(label.performClick());
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("Haruka 加速设置",Shadows.shadowOf(dialog).getTitle());
            assertEquals("仅试验 NPU",dialog.getListView().getAdapter().getItem(1));
            assertEquals("仅试验 GPU",dialog.getListView().getAdapter().getItem(2));
            assertTrue(dialog.getListView().performItemClick(null,2,2));
            assertEquals(2,new AccelerationPolicy(context).mode);
        }
        String key=SelectionStore.save(context,List.of());
        Intent intent=new Intent(context,AssistActivity.class).putExtra("selection",key);
        try(var host=Robolectric.buildActivity(AssistActivity.class,intent).setup()){
            var options=AssistReviewTest.description(host.get().findViewById(android.R.id.content),"辅助标注选项");
            assertNotNull(options);
            assertTrue(options.performClick());
            var menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
            assertTrue(menu.performIdentifierAction(AssistNavigationTest.item(menu,"模型加速配置").getItemId(),0));
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("Haruka 加速设置",Shadows.shadowOf(dialog).getTitle());
            assertEquals(2,dialog.getListView().getCheckedItemPosition());
            dialog.dismiss();
        }
    }
    @Test public void vendorServiceIsPrivateAndRunsOutsideTheGalleryProcess()throws Exception{
        var info=context.getPackageManager().getServiceInfo(new ComponentName(context,AcceleratorService.class),0);
        assertFalse(info.exported);assertEquals(context.getPackageName()+":accelerator",info.processName);
        if(android.os.Build.VERSION.SDK_INT<31)assertFalse(AccelerationPolicy.elite());
    }
    @Test public void packagedGraphMatchesTheNumericallyVerifiedRevision()throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        try(InputStream in=context.getAssets().open("haruka-qnn.onnx")){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1)digest.update(b,0,n);}
        StringBuilder hash=new StringBuilder();for(byte b:digest.digest())hash.append(String.format(Locale.ROOT,"%02x",b&255));
        assertEquals(HarukaGraph.SHA,hash.toString());
    }
}
