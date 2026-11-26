package com.animeshelf.app;

import android.content.Context;
import android.os.Looper;
import android.widget.Toast;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class TaskFeedbackTest {
    private final Context app=RuntimeEnvironment.getApplication();

    @Test public void fastResultsCancelTheirOwnProgressAndReceiveAFullDisplayWindow(){
        TaskFeedback.started(app,"move","正在移动");
        Toast progress=ShadowToast.getLatestToast();
        advance(300);
        TaskFeedback.finished(app,"move","移动成功");
        assertTrue(Shadows.shadowOf(progress).isCancelled());
        Toast firstResult=ShadowToast.getLatestToast();
        assertEquals("移动成功",ShadowToast.getTextOfLatestToast());

        TaskFeedback.started(app,"copy","正在复制");
        TaskFeedback.finished(app,"copy","复制成功");
        advance(1999);
        assertSame(firstResult,ShadowToast.getLatestToast());
        assertFalse(Shadows.shadowOf(firstResult).isCancelled());
        advance(1);
        assertEquals("复制成功",ShadowToast.getTextOfLatestToast());
        assertFalse(ShadowToast.showedToast("正在复制"));
    }

    @Test public void anotherTasksCompletionDoesNotCancelTheCurrentProgress(){
        TaskFeedback.started(app,"save","正在保存元数据");
        Toast progress=ShadowToast.getLatestToast();
        TaskFeedback.finished(app,"rename","重命名成功");
        advance(1999);
        assertSame(progress,ShadowToast.getLatestToast());
        assertFalse(Shadows.shadowOf(progress).isCancelled());
        advance(1);
        assertEquals("重命名成功",ShadowToast.getTextOfLatestToast());
    }

    private void advance(long millis){
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }
}
