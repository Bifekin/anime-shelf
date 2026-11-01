package com.animeshelf.app;
import android.content.*;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class CustomOrderTest {
    Context c;AppDatabase db;List<Long> ids=new ArrayList<>();LibraryQuery q;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);for(int i=0;i<4;i++){Models.MediaItem m=new Models.MediaItem();m.name=i+".jpg";m.uri="content://order/"+i;m.relativePath="Pictures/O'_%/";ids.add(db.upsertMedia(m));}q=new LibraryQuery();q.mode="folder";q.folder="primary|Pictures/O'_%";q.sort="name";}
    @Test public void reorderIsScopedAndInvalidPositionsNeverReplaceSavedOrder(){
        OrderDraft draft=new OrderDraft(ids);draft.selected.addAll(Arrays.asList(ids.get(2),ids.get(3)));draft.begin(ids.get(2));draft.place(ids.get(0),false);draft.end(true);CustomOrder.save(db,q,draft.order);q.sort="custom";assertEquals(Arrays.asList(ids.get(2),ids.get(3),ids.get(0),ids.get(1)),q.ids(db));assertEquals(q.ids(db),q.page(db,0,4).stream().map(m->m.id).collect(java.util.stream.Collectors.toList()));
        draft.begin(ids.get(0));draft.place(null,false);draft.end(false);assertEquals(ids.get(2),q.ids(db).get(0));LibraryQuery other=new LibraryQuery();other.sort="name";assertFalse(CustomOrder.exists(db,other));assertEquals(ids,other.ids(db));
    }
    @Test public void orderBacksUpAndCascadesWhenAPictureRecordIsRemoved()throws Exception{
        CustomOrder.save(db,q,Arrays.asList(ids.get(3),ids.get(0),ids.get(1),ids.get(2)));q.sort="custom";List<Long> expected=q.ids(db);ByteArrayOutputStream out=new ByteArrayOutputStream();LibraryBackup.write(db.getReadableDatabase(),out);File zip=new File(c.getCacheDir(),"order.zip");Files.write(zip.toPath(),out.toByteArray());db.getWritableDatabase().delete("custom_media_order",null,null);LibraryBackup.restore(c,LibraryBackup.inspect(c,Uri.fromFile(zip)));assertTrue(q.ids(db).isEmpty());db.getWritableDatabase().execSQL("UPDATE media SET offline=0");assertEquals(expected,q.ids(db));db.getWritableDatabase().delete("media","id=?",new String[]{""+ids.get(3)});assertEquals(3,q.ids(db).size());assertEquals(3,db.getReadableDatabase().compileStatement("SELECT COUNT(*) FROM custom_media_order").simpleQueryForLong());
    }
}
