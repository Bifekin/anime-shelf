package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SelectionToolbarTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);for(int i=0;i<301;i++){Models.MediaItem m=new Models.MediaItem();m.name=i+".jpg";m.uri="content://selection/"+i;m.relativePath="Pictures/Test/";db.upsertMedia(m);}}
    Object field(Object owner,String name)throws Exception{java.lang.reflect.Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    void drain(){for(int i=0;i<3;i++)ActivitySmokeTest.drain();}
    void drain(PagedGrid pager)throws Exception{for(int i=0;i<2;i++){pager.worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();}}
    void check(Activity a,MediaAdapter adapter,PagedGrid pager,LinearLayout bar)throws Exception{
        drain(pager);assertEquals(301,pager.total);assertTrue(adapter.getCount()<301);adapter.setSelectionMode(true);adapter.toggle(adapter.getItem(0).id);
        TextView title=a.findViewById(R.id.title);
        title.performClick();drain(pager);
        assertEquals(301,adapter.getSelected().size());
        assertEquals("301 / 301 ▾",title.getText().toString());
        title.performClick();drain(pager);
        assertTrue(adapter.getSelected().isEmpty());
        assertFalse(adapter.isSelectionMode());
        assertEquals(View.GONE,bar.getVisibility());
        assertFalse(a.isFinishing());
    }
    @Test public void oneThousandSelectionChangesOnlyReadTheFinalFavoriteSnapshot()throws Exception{
        db.getWritableDatabase().execSQL("WITH RECURSIVE r(n) AS (SELECT 302 UNION ALL SELECT n+1 FROM r WHERE n<1000)"
                +" INSERT INTO media(id,uri,name) SELECT n,'content://selection/'||n||'x','m'||n FROM r");
        db.getWritableDatabase().execSQL("UPDATE media SET favorite=1");
        try(var host=Robolectric.buildActivity(Activity.class).setup().visible()){
            var a=host.get();int[] counts={0,0};
            var ids=new java.util.ArrayList<Long>();
            var bar=SelectionUi.bar(a,()->{
                counts[0]++;counts[1]+=ids.size();return new java.util.ArrayList<>(ids);
            },LibraryQuery::new,()->{});
            a.setContentView(bar);
            for(long id=1;id<=1000;id++){ids.add(id);SelectionUi.enabled(bar,true);}
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(40,java.util.concurrent.TimeUnit.MILLISECONDS);
            drain();
            System.out.println("favorite snapshots="+counts[0]+" totalIds="+counts[1]);
            assertEquals(1,counts[0]);assertEquals(1000,counts[1]);
            assertEquals("取消收藏所选图片",bar.findViewById(R.id.btnFav).getContentDescription());
            SelectionUi.enabled(bar,true);
            SelectionUi.enabled(bar,false);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(40,java.util.concurrent.TimeUnit.MILLISECONDS);
            drain();assertEquals(1,counts[0]);assertFalse(bar.findViewById(R.id.btnFav).isEnabled());
        }
    }
    @Test public void largeSelectionUsesReaderAndKeepsStackActionsAndSmartArchiveLimits() throws Exception {
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity activity=host.get();
            Button anchor=new Button(activity);
            activity.setContentView(anchor);
            host.visible();
            java.util.List<Long> ids=new LibraryQuery().ids(db);
            java.util.concurrent.atomic.AtomicReference<Boolean> mainThread=new java.util.concurrent.atomic.AtomicReference<>();
            SelectionUi.check(activity,ids,()->android.os.Looper.myLooper()==android.os.Looper.getMainLooper(),mainThread::set);
            drain();
            assertEquals(Boolean.FALSE,mainThread.get());
            StackSelection selection=new StackSelection();
            selection.use(java.util.Map.of(ids.get(0),new StackSelection.Card(7L,3)));
            selection.addAll(ids);
            PopupMenu menu=SelectionActions.show(activity,anchor,selection.snapshot(ids),new LibraryQuery(),()->{});
            drain();
            assertNotNull(menu.getMenu().findItem(42));
            assertNotNull(menu.getMenu().findItem(43));
            assertNotNull(menu.getMenu().findItem(40));
            menu.dismiss();

            db.softDelete(ids.get(ids.size()-1));
            LibraryQuery smart=new LibraryQuery();
            smart.mode="smart";
            PopupMenu locked=SelectionUi.menu(activity,anchor,ids,smart,()->{});
            ids.clear();
            drain();
            assertNotNull(locked.getMenu().findItem(7));
            assertNull(locked.getMenu().findItem(1));
            assertNull(locked.getMenu().findItem(21));
            assertNull(locked.getMenu().findItem(R.id.btnRating));
            locked.dismiss();
        }
    }

    @Test public void sharePreservesOrderAndRejectsAWholeBatchIfOneImageIsHiddenOrPending(){
        try(var host=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=host.get();
            java.util.List<Long> ids=new LibraryQuery().ids(db).subList(0,3);
            SelectionUi.share(a,ids);
            drain();
            Intent chooser=Shadows.shadowOf(a).getNextStartedActivity();
            assertNotNull(chooser);
            Intent share=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
            assertNotNull(share);
            for(int i=0;i<ids.size();i++){
                assertEquals(db.getMedia(ids.get(i)).uri,share.getClipData().getItemAt(i).getUri().toString());
            }
            var sql=db.getWritableDatabase();
            sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{ids.get(1)});
            SelectionUi.share(a,ids);
            drain();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
            sql.execSQL("UPDATE media SET hidden=0 WHERE id=?",new Object[]{ids.get(1)});
            sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                    +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'u','p','d','n','h','s','v',0,2,'k')",
                    new Object[]{ids.get(1)});
            SelectionUi.share(a,ids);
            drain();
            assertNull(Shadows.shadowOf(a).getNextStartedActivity());
        }
    }

    @Test public void folderCounterExitsSelectionAfterClearingAllPages()throws Exception{
        try(ActivityController<GalleryActivity> host=Robolectric.buildActivity(GalleryActivity.class,new Intent(c,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath","primary|Pictures/Test").putExtra("title","Test")).setup()){
            drain();GalleryActivity a=host.get();check(a,(MediaAdapter)field(a,"adapter"),(PagedGrid)field(a,"pager"),(LinearLayout)a.findViewById(R.id.selectionBar));
        }
    }
    @Test public void mainCounterUsesTheSameToggleWithoutBottomCount()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",0)).setup()){
            drain();MainActivity a=host.get();check(a,(MediaAdapter)field(a,"photosAdapter"),(PagedGrid)field(a,"photosPager"),(LinearLayout)field(a,"selectionBar"));assertNull(((TextView)field(a,"selectionCount")).getParent());
        }
    }
    @Test public void lastManualDeselectionExitsWithoutChangingThePictureDrawable(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            MediaAdapter adapter=new MediaAdapter(host.get());adapter.setItems(db.rawMedia("SELECT * FROM media LIMIT 1",null));adapter.setSelectionMode(true);long id=adapter.getItem(0).id;adapter.toggleFromTap(id);assertTrue(adapter.isSelectionMode());FrameLayout cell=(FrameLayout)adapter.getView(0,null,new GridView(host.get()));assertTrue(cell.findViewById(R.id.selectionOverlay) instanceof SelectionOverlay);assertEquals(View.VISIBLE,cell.findViewById(R.id.selectionOverlay).getVisibility());ImageView image=cell.findViewById(R.id.image);android.graphics.drawable.ColorDrawable bitmap=new android.graphics.drawable.ColorDrawable(0xff123456);image.setImageDrawable(bitmap);image.setScaleX(.96f);image.setScaleY(.96f);ThumbnailPress.reset(image);assertSame(bitmap,image.getDrawable());assertEquals(1f,image.getScaleX(),0);adapter.toggleFromTap(id);assertFalse(adapter.isSelectionMode());assertTrue(adapter.getSelected().isEmpty());
        }
    }
}
