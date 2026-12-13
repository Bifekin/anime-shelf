package com.animeshelf.app;

import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.RecyclerView;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static com.animeshelf.app.HarukaDictionaryIndex.QueryMode.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
public class HarukaDictionaryIndexTest {
    @Test public void realVocabularySupportsBothDirectionsAndLimitsBroadMatches() throws Exception {
        var app=RuntimeEnvironment.getApplication();
        var index=HarukaDictionaryIndex.load(app);
        assertSame(index,HarukaDictionaryIndex.load(app));
        assertEquals(AssistEngine.HARUKA.outputs,index.search("",AUTO).total());
        var entry=index.search("长发",ZH_TO_EN).entries().get(0);
        assertEquals("long_hair",entry.english());
        assertEquals("长发",entry.chinese());
        assertEquals(2,entry.index());
        assertEquals(0,index.search("long_hair",ZH_TO_EN).total());
        assertEquals(0,index.search("长发",EN_TO_ZH).total());
        assertSame(entry,index.search("长发",AUTO).entries().get(0));
        assertSame(entry,index.search(" LONG hair ",AUTO).entries().get(0));
        var english=index.search("long hair",EN_TO_ZH);
        assertEquals(english,index.search("long_hair",EN_TO_ZH));
        assertSame(entry,english.entries().get(0));
        int previous=-1,last=-1;
        for(var row:english.entries()){
            int rank=row.englishLower().equals("long hair")?0:row.englishLower().startsWith("long hair")?1:2;
            assertTrue(rank>previous||rank==previous&&row.index()>last);
            previous=rank;
            last=row.index();
        }
        assertEquals(2,previous);
        var broad=index.search("a",AUTO);
        assertTrue(broad.total()>200);
        assertEquals(200,broad.entries().size());
        assertThrows(UnsupportedOperationException.class,()->broad.entries().clear());
        System.out.println("PLAN52 tags="+index.search("",AUTO).total()+" matches(a)="+broad.total());
    }

    private void settle(HarukaDictionaryActivity screen) throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(125));
        TaskUi.interactionWorker.submit(()->{}).get(30,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        GalleryInteractionTest.layout(screen.findViewById(android.R.id.content),360,800);
    }

    @Test public void internalScreenSwitchesModesAndCopiesBothLabels() throws Exception {
        var app=RuntimeEnvironment.getApplication();
        var intent=new Intent(app,HarukaDictionaryActivity.class);
        assertFalse(app.getPackageManager().getActivityInfo(intent.getComponent(),0).exported);
        try(var host=Robolectric.buildActivity(HarukaDictionaryActivity.class).setup().visible()){
            var screen=host.get();
            EditText input=ReflectionHelpers.getField(screen,"input");
            LinearLayout modes=ReflectionHelpers.getField(screen,"modes");
            RecyclerView list=ReflectionHelpers.getField(screen,"list");
            input.setText("a");
            input.setText("长发");
            modes.getChildAt(2).performClick();
            settle(screen);
            assertEquals(0,list.getAdapter().getItemCount());
            modes.getChildAt(1).performClick();
            settle(screen);
            assertEquals("输入中文翻译查英文标签",input.getHint().toString());
            View row=list.findViewHolderForAdapterPosition(0).itemView;
            assertNotNull(SettingsLayoutTest.text(row,"长发"));
            assertNotNull(SettingsLayoutTest.text(row,"long_hair"));
            var clipboard=screen.getSystemService(ClipboardManager.class);
            row.performClick();
            assertEquals("long_hair",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertTrue(row.performLongClick());
            assertEquals("长发",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            modes.getChildAt(0).performClick();
            input.setText("long hair");
            settle(screen);
            assertTrue(list.getAdapter().getItemCount()>0);
            ((LinearLayout)input.getParent()).getChildAt(1).performClick();
            settle(screen);
            assertEquals(0,list.getAdapter().getItemCount());
        }
    }
}
