package com.animeshelf.app;

import android.content.Context;
import android.widget.TextView;
import java.io.File;
import java.nio.file.Files;
import java.util.Calendar;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN")
public class SettingsDiagnosticsTest {
    private static File entry(String name,int minute){
        Calendar clock=Calendar.getInstance();
        clock.set(2020,Calendar.MAY,10,15,minute,0);
        return new File(name){
            @Override public long lastModified(){return clock.getTimeInMillis();}
        };
    }

    @Test public void crashTimeNeverComesFromALaterStallOrUnknownFile(){
        File older=entry("crash-20200510-150100-010.log",1);
        File recent=entry("crash-20200510-151000-001.log",10);
        File stall=entry("anr-20200510-152000-110.log",20);
        File other=entry("private-album.log",21);
        assertEquals("",DiagnosticLogs.indicator(new File[0]));
        assertEquals("诊断记录 1",DiagnosticLogs.indicator(new File[]{other}));
        assertEquals("卡顿 1 · 05/10 15:20",DiagnosticLogs.indicator(new File[]{stall}));
        assertEquals("崩溃 2 · 05/10 15:10 · 卡顿 1",
                DiagnosticLogs.indicator(new File[]{other,stall,recent,older}));
    }

    @Test public void settingHomeUsesOnlyFileMetadataAndClearsNoticeOnResume()throws Exception{
        new LibraryDatabaseTest().setup();
        Context app=RuntimeEnvironment.getApplication();
        File dir=new File(app.getFilesDir(),"crashes");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        File log=new File(dir,"crash-20200510-151000-001.log");
        try{
            Files.write(log.toPath(),"secret/path".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(log.setLastModified(entry(log.getName(),10).lastModified()));
            try(var h=Robolectric.buildActivity(ToolsActivity.class).setup()){
                SettingsLayoutTest.settle();
                var a=h.get();
                var row=SettingsLayoutTest.action(a,"帮助与诊断");
                String brief="崩溃 1 · 05/10 15:10";
                assertEquals("帮助与诊断，"+brief,row.getContentDescription().toString());
                TextView summary=(TextView)SettingsLayoutTest.text(row,brief);
                assertNotNull(summary.getCompoundDrawablesRelative()[0]);
                h.pause().stop();
                assertTrue(log.delete());
                h.restart().start().resume();
                SettingsLayoutTest.settle();
                assertEquals("帮助与诊断",SettingsLayoutTest.action(a,"帮助与诊断").getContentDescription());
                assertNull(SettingsLayoutTest.text(a.body,brief));
            }
        }finally{Files.deleteIfExists(log.toPath());}
    }
}
