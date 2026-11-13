package com.animeshelf.app;

import android.content.Context;
import android.util.JsonReader;
import java.io.StringReader;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static com.animeshelf.app.ModelAcceleration.Backend.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34)
public class ModelAccelerationTest {
    @Test public void registrationAndCpuOnlyTraceCannotBeReportedAsHardware()throws Exception{
        assertFalse(trace("[{\"cat\":\"Session\",\"args\":{\"provider\":\"QNNExecutionProvider\"}},"
                +"{\"cat\":\"Node\",\"args\":{\"provider\":\"CPUExecutionProvider\"}}]"));
        assertTrue(trace("[{\"cat\":\"Node\",\"args\":{\"provider\":\"CPUExecutionProvider\"}},"
                +"{\"args\":{\"data\":[1,2],\"provider\":\"QNNExecutionProvider\"},\"cat\":\"Node\"}]"));
    }
    @Test public void onlyMeaningfulSpeedupAndComparableScoresPass(){
        assertFalse(ModelAcceleration.faster(100,95));
        assertTrue(ModelAcceleration.faster(100,75));
        assertTrue(ModelAcceleration.comparable(new float[]{.1f,.49f,.96f},new float[]{.1f,.499f,.958f}));
        assertFalse(ModelAcceleration.comparable(new float[]{.9f,.05f},new float[]{.05f,.9f}));
        assertFalse(ModelAcceleration.comparable(new float[]{.1f},new float[]{Float.NaN}));
    }
    @Test public void interruptedBackendIsSkippedAndClearingResultsKeepsMode(){
        Context c=RuntimeEnvironment.getApplication();
        ModelAcceleration.mode(c,1);ModelAcceleration.reset(c);
        ModelAcceleration pix=new ModelAcceleration(c,AssistEngine.PIXAI);
        assertEquals(GPU,pix.order()[0]);
        pix.save(GPU,"GPU");
        pix.probing(GPU);
        ModelAcceleration next=new ModelAcceleration(c,AssistEngine.PIXAI);
        assertEquals(GPU,next.interrupted());next.skipAfterInterruption(GPU);
        assertNull(next.saved());assertTrue(next.skip(GPU));assertFalse(next.skip(NPU));
        assertFalse(new ModelAcceleration(c,AssistEngine.WD).skip(GPU));
        next.save(NPU,"NPU");assertEquals(NPU,new ModelAcceleration(c,AssistEngine.PIXAI).saved());
        ModelAcceleration.reset(c);
        assertEquals(1,ModelAcceleration.mode(c));assertNull(next.saved());assertFalse(next.skip(GPU));
    }
    private static boolean trace(String input)throws Exception{
        try(JsonReader reader=new JsonReader(new StringReader(input))){return ModelAcceleration.usedQnn(reader);}
    }
}
