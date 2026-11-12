package com.animeshelf.app;

import android.content.Context;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.widget.GridView;
import java.util.Collections;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class GalleryScanUiTest {
    public static class Host extends BaseGalleryActivity {
        int scans;
        boolean finishImmediately;
        @Override void requestPullScan(){
            scans++;
            if(finishImmediately){scanRunning(true);scanRunning(false);}
        }
    }
    private static void scanRunning(boolean active){
        org.robolectric.util.ReflectionHelpers.callStaticMethod(ScanService.class,"setLibraryRunning",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(boolean.class,active));
    }
    @Test public void manualSpinnerStaysVisibleAfterAnImmediateRefresh(){
        try(ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup()){
            Host activity=controller.get();
            activity.finishImmediately=true;
            PullScanLayout pull=new PullScanLayout(activity);
            GridView grid=new GridView(activity);
            pull.addView(grid);
            activity.setContentView(pull);
            pull.bind(activity,grid,()->false);
            intercept(pull,MotionEvent.ACTION_DOWN,0);
            assertTrue(intercept(pull,MotionEvent.ACTION_MOVE,200));
            release(pull,200);
            assertTrue(org.robolectric.util.ReflectionHelpers.<Boolean>getField(pull,"spinning"));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(649));
            assertTrue(org.robolectric.util.ReflectionHelpers.<Boolean>getField(pull,"spinning"));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2));
            assertFalse(org.robolectric.util.ReflectionHelpers.<Boolean>getField(pull,"spinning"));
        }finally{scanRunning(false);}
    }
    @Test public void pullOnlyScansOnReleaseAtTopAndOutsideSelection(){
        try(ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup()){
            Host activity=controller.get();
            PullScanLayout pull=new PullScanLayout(activity);
            boolean[] blocked={false};
            boolean[] scrolled={false};
            GridView grid=new GridView(activity){
                @Override public boolean canScrollVertically(int direction){return direction<0&&scrolled[0];}
            };
            pull.addView(grid);
            activity.setContentView(pull);
            pull.bind(activity,grid,()->blocked[0]);
            assertFalse(intercept(pull,MotionEvent.ACTION_DOWN,0));
            assertTrue(intercept(pull,MotionEvent.ACTION_MOVE,25));
            release(pull,25);
            assertEquals(0,activity.scans);
            assertFalse(intercept(pull,MotionEvent.ACTION_DOWN,0));
            assertTrue(intercept(pull,MotionEvent.ACTION_MOVE,200));
            assertEquals(0,activity.scans);
            release(pull,200);
            assertEquals(1,activity.scans);
            blocked[0]=true;
            assertFalse(intercept(pull,MotionEvent.ACTION_DOWN,0));
            assertFalse(intercept(pull,MotionEvent.ACTION_MOVE,200));
            blocked[0]=false;
            scrolled[0]=true;
            assertFalse(intercept(pull,MotionEvent.ACTION_DOWN,0));
            assertFalse(intercept(pull,MotionEvent.ACTION_MOVE,200));
            assertEquals(1,activity.scans);
        }
    }
    private boolean intercept(PullScanLayout view,int action,int y){
        MotionEvent event=MotionEvent.obtain(0,20,action,20,y,0);
        try{return view.onInterceptTouchEvent(event);}finally{event.recycle();}
    }
    private void release(PullScanLayout view,int y){
        MotionEvent event=MotionEvent.obtain(0,25,MotionEvent.ACTION_UP,20,y,0);
        try{assertTrue(view.onTouchEvent(event));}finally{event.recycle();}
    }
    @Implements(MediaStore.class)
    public static class MediaState {
        static long generation;
        static String version;
        @Implementation protected static Set<String> getExternalVolumeNames(Context context){return Collections.singleton("external_primary");}
        @Implementation protected static long getGeneration(Context context,String volume){return generation;}
        @Implementation protected static String getVersion(Context context,String volume){return version;}
    }
    @Test @Config(shadows=MediaState.class)
    public void unchangedSystemIndexDoesNotTriggerRepeatScan()throws Exception{
        new ActivitySmokeTest().setup();
        Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        MediaScanner scanner=new MediaScanner(context,db);
        MediaState.generation=22;
        MediaState.version="first";
        assertTrue(scanner.needsScan(false));
        MediaScanner.VolumeState state=scanner.volumeState("external_primary");
        db.getWritableDatabase().execSQL("INSERT INTO scan_state VALUES(?,?,?)",
                new Object[]{"external_primary",state.version,state.generation});
        assertFalse(scanner.needsScan(true));
        MediaState.generation++;
        assertTrue(scanner.needsScan(false));
        MediaState.generation--;
        MediaState.version="rebuilt";
        assertTrue(scanner.needsScan(false));
    }

    @Test @Config(shadows={MediaState.class,TrashDeletionTest.PermissionEnvironment.class})
    public void quickScansIndexChangesAndCurrentXmpWhileFullFindsUnindexedFolders()throws Exception{
        new ActivitySmokeTest().setup();
        Context context=RuntimeEnvironment.getApplication();
        AppDatabase db=AppDatabase.get(context);
        java.io.File root=new java.io.File(context.getFilesDir(),"scope-"+java.util.UUID.randomUUID());
        java.io.File changed=new java.io.File(root,"Pictures/New"),other=new java.io.File(root,"Pictures/Other"),
                unindexed=new java.io.File(root,"Download/Unindexed"),hidden=new java.io.File(root,"Pictures/Hidden");
        for(java.io.File folder:new java.io.File[]{changed,other,unindexed,hidden})assertTrue(folder.mkdirs());
        java.io.File photo=mediaFile(changed,"changed.png"),untouched=mediaFile(other,"other.png");
        mediaFile(unindexed,"unindexed.png");
        mediaFile(hidden,"hidden.png");
        assertTrue(new java.io.File(hidden,".nomedia").createNewFile());
        sidecar(changed,"changed",2);
        sidecar(other,"other",4);
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        MediaState.version="scan-test";
        MediaState.generation=22;
        try{
            Models.MediaItem existing=new Models.MediaItem();
            existing.name=untouched.getName();existing.path=untouched.getAbsolutePath();existing.relativePath="Pictures/Other/";
            existing.uri=android.net.Uri.fromFile(untouched).toString();existing.mime="image/png";
            existing.size=untouched.length();existing.dateModified=untouched.lastModified();
            long otherId=db.upsertMedia(existing);
            MediaScanner initial=new MediaScanner(context,db);
            MediaScanner.VolumeState state=initial.volumeState("external_primary");
            db.getWritableDatabase().execSQL("INSERT INTO scan_state VALUES(?,?,?)",
                    new Object[]{"external_primary",state.version,state.generation});
            MediaState.generation++;
            org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media",new android.content.ContentProvider(){
                public boolean onCreate(){return true;}
                public android.database.Cursor query(android.net.Uri uri,String[] projection,String selection,String[] args,String sort){
                    android.database.MatrixCursor rows=new android.database.MatrixCursor(projection);
                    if(uri.getPath().contains("/images/")){
                        if(projection.length==1)rows.addRow(new Object[]{7});
                        else rows.addRow(new Object[]{7,photo.getName(),"image/png",photo.length(),1,photo.lastModified()/1000,0,0,"Pictures/New/",0});
                    }
                    return rows;
                }
                public String getType(android.net.Uri uri){return "image/png";}
                public android.net.Uri insert(android.net.Uri uri,android.content.ContentValues values){return null;}
                public int delete(android.net.Uri uri,String where,String[] args){return 0;}
                public int update(android.net.Uri uri,android.content.ContentValues values,String where,String[] args){return 0;}
            });
            MediaScanner.Callback callback=new MediaScanner.Callback(){
                public void onProgress(int done,int total){}
                public void onDone(int found){}
                public void onError(String message){fail(message);}
            };
            new MediaScanner(context,db).scan(false,Collections.emptySet(),callback);
            assertEquals(2,db.rawMedia("SELECT * FROM media",null).size());
            Models.MediaItem imported=db.rawMedia("SELECT * FROM media WHERE name='changed.png'",null).get(0);
            assertEquals(2,imported.rating);
            assertEquals(0,db.getMedia(otherId).rating);

            java.io.File xmp=new java.io.File(changed,"changed.xmp");
            long time=xmp.lastModified();
            sidecar(changed,"changed",3);
            assertTrue(xmp.setLastModified(time));
            new MediaScanner(context,db).scan(false,Collections.singleton("primary|Pictures/New"),callback);
            assertEquals(3,db.getMedia(imported.id).rating);
            assertEquals(0,db.getMedia(otherId).rating);

            new MediaScanner(context,db).scan(true,Collections.emptySet(),callback);
            assertEquals(4,db.getMedia(otherId).rating);
            assertEquals(1,db.rawMedia("SELECT * FROM media WHERE name='unindexed.png' AND offline=0",null).size());
            assertTrue(db.rawMedia("SELECT * FROM media WHERE name='hidden.png'",null).isEmpty());
        }finally{TrashDeletionTest.PermissionEnvironment.allowed=false;}
    }
    private static java.io.File mediaFile(java.io.File folder,String name)throws Exception{
        java.io.File file=new java.io.File(folder,name);
        java.nio.file.Files.write(file.toPath(),new byte[]{1,2,3});
        return file;
    }
    private static void sidecar(java.io.File folder,String name,int rating)throws Exception{
        java.nio.file.Files.write(new java.io.File(folder,name+".xmp").toPath(),
                XmpCodec.write(null,Collections.emptyList(),rating,false));
    }

    @Test public void quickFolderScopesStayWithinTheAuthorizedTree(){
        assertEquals("primary:Pictures/Sub",ScanDirectories.documentId("primary:Pictures",new ScanFolder("primary","Pictures/Sub")));
        assertEquals("primary:Pictures/Sub",ScanDirectories.documentId("primary:",new ScanFolder("external_primary","Pictures/Sub")));
        assertEquals("home:Reports",ScanDirectories.documentId("home:",new ScanFolder("primary","Documents/Reports")));
        assertNull(ScanDirectories.documentId("primary:Pictures",new ScanFolder("primary","Pictures2/Sub")));
    }
}
