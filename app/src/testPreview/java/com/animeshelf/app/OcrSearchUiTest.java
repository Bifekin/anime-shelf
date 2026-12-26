package com.animeshelf.app;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static com.animeshelf.app.GlobalSearch.Category.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=OcrAccessTest.Stat.class,instrumentedPackages="com.animeshelf.app")
public class OcrSearchUiTest {
    private static final String TERM="OCR_UI_000184";
    private Application app;
    @Rule public TemporaryFolder files=new TemporaryFolder();
    private AppDatabase db;

    @Before public void prepare() throws Exception {
        app=OcrIndexTest.cleanApp();
        ActivitySmokeTest.resetFileJobs(app);
        app.getSharedPreferences("search_history",0).edit().clear().commit();
        db=AppDatabase.get(app);
        OcrAccessTest.Stat.inode=32;
    }
    @After public void clean() {
        OcrAccessTest.Stat.opened=null;
        OcrIndexTest.closeApp(app);
    }
    private static <T> T field(Object instance,String key){
        return ReflectionHelpers.getField(instance,key);
    }
    private static SearchSpec search(){
        var query=new SearchSpec();
        query.fields.clear();query.fields.add(IMAGE_TEXT);query.term=TERM;
        return query;
    }
    private static void drain(PagedGrid pager) throws Exception {
        for(int i=0;i<3;i++){
            pager.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test public void fieldIsExplicitAndClearingTheTermKeepsItForThisVisitOnly(){
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            a.showFilters(SearchDraft.FIELDS);
            var panel=a.panel;
            View root=panel.sheet.findViewById(android.R.id.content);
            CheckBox ocr=root.findViewWithTag("field:IMAGE_TEXT");
            assertFalse(ocr.isChecked());
            ocr.performClick();assertTrue(ocr.isChecked());
            assertTrue(panel.draft.spec.fields.contains(FILES));
            ocr.performLongClick();assertEquals(Set.of(IMAGE_TEXT),panel.draft.spec.fields);
            ocr.performLongClick();assertEquals(GlobalSearch.Category.regular(),panel.draft.spec.fields);
            ocr.performLongClick();root.findViewWithTag("apply").performClick();
            EditText input=field(a,"input");
            input.setText(TERM);
            assertFalse(input.isSaveEnabled());
            assertNotEquals(0,a.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE);
            input.setText("");
            SearchSpec applied=field(a,"spec");
            assertTrue(applied.hasOcr());
            assertFalse(applied.active());
            assertFalse(OcrIndex.exists(app));
        }
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            SearchSpec fresh=field(host.get(),"spec");
            assertFalse(fresh.hasOcr());
        }
    }

    @Test public void privateKeywordsNeverEnterHistoryFilterDraftOrProcessState() throws Exception {
        var q=search();q.fields.add(FILES);
        var history=new SearchHistory(app);
        history.record(q);history.save(null,"private",q);
        assertTrue(history.recent.isEmpty());assertTrue(history.saved.isEmpty());
        assertFalse(SearchHistory.archive(app).toString().contains(TERM));
        var state=new Bundle();
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            a.apply(q);
            a.showFilters(SearchDraft.FIELDS);
            var sheet=new Bundle();a.panel.save(sheet);
            assertFalse(sheet.getString("draft").contains(TERM));
            a.onSaveInstanceState(state);
            assertTrue(state.getBoolean("privateVisit"));
            assertFalse(state.containsKey("spec"));assertFalse(state.containsKey("sheet"));
            assertFalse(OcrEntry.privateQuery(q.query()).contains(TERM));
            host.recreate();
            SearchSpec restored=field(host.get(),"spec");
            assertEquals(TERM,restored.term);
            assertTrue(restored.hasOcr());
        }
        try(var fresh=Robolectric.buildActivity(GlobalSearchActivity.class).create(state).start().resume()){
            SearchSpec reset=field(fresh.get(),"spec");
            assertEquals("",reset.term);assertFalse(reset.hasOcr());
        }
    }

    private void index(String filename) throws Exception {
        File f=files.newFile(filename).getCanonicalFile();
        Files.write(f.toPath(),new byte[]{1,2,3});
        OcrAccessTest.Stat.opened=f;
        var item=new Models.MediaItem();
        item.path=f.getPath();item.uri=Uri.fromFile(f).toString();item.name=filename;
        item.mime="image/jpeg";item.size=f.length();item.dateModified=f.lastModified();
        item.id=db.upsertMedia(item);
        String stamp=OcrAccess.check(app,item).stamp();
        OcrIndex.get(app).put(item,stamp,false,false,List.of(new OcrSession.Line(0,TERM,null)));
    }

    @Test public void committedResultsWaitForRefreshButRevocationsInvalidateImmediately() throws Exception {
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            var a=host.get();
            PagedGrid pager=field(a,"pager");
            TextView status=field(a,"status");
            LinearLayout suggestions=field(a,"suggestions");
            BroadcastReceiver receiver=field(a,"ocrChanges");
            Intent change=new Intent(app.getPackageName()+".OCR_CHANGED");
            a.apply(search());drain(pager);
            assertFalse(OcrIndex.exists(app));
            assertNotNull(status.getText().toString(),suggestions.findViewWithTag("hint:ocr"));
            assertEquals(0,pager.rawSearchCount());
            index("private-test.jpg");
            receiver.onReceive(a,change);
            assertTrue(status.getText().toString(),status.getText().toString().contains("点此刷新"));
            assertEquals(0,pager.rawSearchCount());
            status.performClick();drain(pager);
            assertEquals(status.getText().toString(),1,pager.rawSearchCount());
            assertNotNull(suggestions.findViewWithTag("hint:ocr"));
            OcrIndex.clearAll(app);
            receiver.onReceive(a,change.putExtra("destructive",true));
            assertFalse((boolean)field(a,"ready"));
            TextView open=field(a,"open");
            assertFalse(open.isEnabled());
            host.pause().resume();
            assertEquals(View.VISIBLE,a.findViewById(android.R.id.content).getVisibility());
        }
    }
}
