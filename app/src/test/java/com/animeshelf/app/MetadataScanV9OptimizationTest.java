package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.exifinterface.media.ExifInterface;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowEnvironment;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataScanV9OptimizationTest {
    private Context context;
    private AppDatabase db;

    @Before
    public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        db = AppDatabase.get(context);
        FolderRules.settings(context).edit().clear().commit();
        Shadows.shadowOf((Application) context).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    }

    private static final class MockRow {
        final long id;
        final String name;
        final String relativePath;
        final long size;
        final long modifiedSec;
        final long generation;

        MockRow(long id, String name, String relativePath, long size, long modifiedSec, long generation) {
            this.id = id;
            this.name = name;
            this.relativePath = relativePath;
            this.size = size;
            this.modifiedSec = modifiedSec;
            this.generation = generation;
        }
    }

    private static final class FakeMediaStoreProvider extends ContentProvider {
        final List<MockRow> images = new ArrayList<>();
        int fullIdCursorIterations = 0;
        long selectedVideo;
        boolean failImageIds;
        Runnable afterImageQuery;

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            String path = uri.getPath();
            if (path == null || !path.contains("/images/")) {
                MatrixCursor rows=new MatrixCursor(projection);
                if(selectedVideo!=0&&projection.length==1&&"_id".equals(projection[0]))
                    rows.addRow(new Object[]{selectedVideo});
                return rows;
            }
            if (projection.length == 1 && "_id".equals(projection[0])) {
                if(failImageIds)return null;
                MatrixCursor rows = new MatrixCursor(projection) {
                    @Override
                    public long getLong(int column) {
                        fullIdCursorIterations++;
                        return super.getLong(column);
                    }
                };
                for (MockRow r : images) rows.addRow(new Object[]{r.id});
                return rows;
            }
            long minGen = 0;
            if (selection != null && selection.contains("generation_modified>?") && args != null && args.length > 0) {
                minGen = Long.parseLong(args[0]);
            }
            MatrixCursor rows = new MatrixCursor(projection);
            for (MockRow r : images) {
                if (r.generation > minGen) {
                    rows.addRow(new Object[]{r.id, r.name, "image/png", r.size, 1000L, r.modifiedSec, 64, 64, r.relativePath, 0L});
                }
            }
            if(afterImageQuery!=null){
                Runnable hook=afterImageQuery;
                afterImageQuery=null;
                hook.run();
            }
            return rows;
        }

        @Override public String getType(Uri uri) { return "image/png"; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String where, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
    }

    private static final MediaScanner.Callback REQUIRE_SCAN = new MediaScanner.Callback() {
        @Override public void onProgress(int done, int total) {}
        @Override public void onDone(int found) {}
        @Override public void onError(String message) { fail(message); }
    };

    @Test
    @Config(shadows={GalleryScanUiTest.MediaState.class,TrashDeletionTest.PermissionEnvironment.class})
    public void quickPairingOnlyTouchesNewNamesAndNeverRebuildsAnUnrelatedDissolvedGroup()throws Exception{
        File root=new File(context.getFilesDir(),"incremental-pairs-"+UUID.randomUUID());
        File folder=new File(root,"Pictures/A");
        assertTrue(folder.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        var provider=new FakeMediaStoreProvider();
        ShadowContentResolver.registerProviderInternal("media",provider);
        GalleryScanUiTest.MediaState.version="pairs";
        GalleryScanUiTest.MediaState.generation=10;
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        var prefs=context.getSharedPreferences("display",0);
        var scope=Set.of("primary|Pictures/A");
        try{
            prefs.edit().putBoolean("autoStackSameName",true).commit();
            for(String name:List.of("manual.png","manual.jpg","new.jpg")){
                Files.write(new File(folder,name).toPath(),new byte[]{1,2,3});
            }
            MediaScanner scanner=new MediaScanner(context,db);
            scanner.scan(false,scope,REQUIRE_SCAN);
            long original=count("SELECT stack_id FROM media WHERE name='manual.png'");
            assertTrue(original>0);
            new StackRepository(db).dissolve(List.of(original));
            Files.write(new File(folder,"manual.jpg").toPath(),new byte[]{4,5,6,7});
            Files.write(new File(folder,"new.png").toPath(),new byte[]{2,3});
            scanner.scan(false,scope,REQUIRE_SCAN);
            assertEquals(0,count("SELECT stack_id FROM media WHERE name='manual.png'"));
            assertEquals(2,count("SELECT COUNT(*) FROM media WHERE name LIKE 'new.%' AND stack_id>0"));
            assertEquals(1,new StackRepository(db).sameNameCandidates().size());
            scanner.scan(false,scope,REQUIRE_SCAN);
            assertEquals(0,count("SELECT stack_id FROM media WHERE name='manual.jpg'"));
            assertNull(scanner.pairing);
            scanner.scan(true,Set.of(),REQUIRE_SCAN);
            assertEquals(4,count("SELECT COUNT(*) FROM media WHERE stack_id>0"));
        }finally{
            prefs.edit().remove("autoStackSameName").commit();
            TrashDeletionTest.PermissionEnvironment.allowed=false;
        }
    }

    @Test
    @Config(shadows={GalleryScanUiTest.MediaState.class,TrashDeletionTest.PermissionEnvironment.class})
    public void indexedMovePairsBothOldAndNewStemAndRechecksAnOfflineReturn()throws Exception{
        File root=new File(context.getFilesDir(),"indexed-pairs-"+UUID.randomUUID());
        File a=new File(root,"Pictures/A"),b=new File(root,"Pictures/B");
        assertTrue(a.mkdirs());assertTrue(b.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        var provider=new FakeMediaStoreProvider();
        ShadowContentResolver.registerProviderInternal("media",provider);
        GalleryScanUiTest.MediaState.version="moves";
        GalleryScanUiTest.MediaState.generation=10;
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        var prefs=context.getSharedPreferences("display",0);
        try{
            prefs.edit().putBoolean("autoStackSameName",false).commit();
            File source=new File(a,"old.jpg"),target=new File(b,"new.jpg");
            for(File image:List.of(source,new File(a,"old.png"),new File(a,"old.gif"),new File(b,"new.png"))){
                Files.write(image.toPath(),new byte[]{1,2,3});
            }
            provider.images.add(new MockRow(1,"old.jpg","Pictures/A/",source.length(),source.lastModified()/1000L,10));
            var scanner=new MediaScanner(context,db);
            scanner.scan(false,Set.of("primary|Pictures/A","primary|Pictures/B"),REQUIRE_SCAN);
            assertEquals(0,count("SELECT COUNT(*) FROM media_stacks"));
            Files.move(source.toPath(),target.toPath());
            provider.images.set(0,new MockRow(1,"new.jpg","Pictures/B/",target.length(),target.lastModified()/1000L,11));
            GalleryScanUiTest.MediaState.generation=11;
            prefs.edit().putBoolean("autoStackSameName",true).commit();
            scanner.scan(false,Set.of(),REQUIRE_SCAN);
            assertEquals(2,count("SELECT COUNT(*) FROM media_stacks"));
            assertEquals(4,count("SELECT COUNT(*) FROM media WHERE stack_id>0"));

            long stack=count("SELECT stack_id FROM media WHERE name='new.jpg'");
            new StackRepository(db).dissolve(List.of(stack));
            db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE name='new.jpg'");
            provider.images.set(0,new MockRow(1,"new.jpg","Pictures/B/",target.length(),target.lastModified()/1000L,12));
            GalleryScanUiTest.MediaState.generation=12;
            scanner.scan(false,Set.of(),REQUIRE_SCAN);
            assertEquals(2,count("SELECT COUNT(*) FROM media_stacks"));
        }finally{
            prefs.edit().remove("autoStackSameName").commit();
            TrashDeletionTest.PermissionEnvironment.allowed=false;
        }
    }

    private FakeMediaStoreProvider limitedSelection() throws Exception {
        var app=Shadows.shadowOf((Application)context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        GalleryScanUiTest.MediaState.version="selected";
        GalleryScanUiTest.MediaState.generation=10;
        File root=new File(context.getFilesDir(),"selected-"+UUID.randomUUID());
        File dir=new File(root,"Pictures/Selected");
        assertTrue(dir.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        FakeMediaStoreProvider provider=new FakeMediaStoreProvider();
        ShadowContentResolver.registerProviderInternal("media",provider);
        for(int i=1;i<=4;i++){
            File file=new File(dir,"s"+i+".png");
            Files.write(file.toPath(),new byte[]{1,2,(byte)i});
            assertTrue(file.setLastModified(1_700_000_000_000L));
            provider.images.add(new MockRow(i,file.getName(),"Pictures/Selected/",
                    file.length(),file.lastModified()/1000L,10));
        }
        return provider;
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void reselectionWithSameCountAndGenerationRefreshesOnlyAccessibleImages() throws Exception {
        FakeMediaStoreProvider provider=limitedSelection();
        MockRow third=provider.images.remove(2);
        MediaScanner scanner=new MediaScanner(context,db);
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        assertEquals(3,count("SELECT COUNT(*) FROM media WHERE offline=0"));
        assertFalse(scanner.needsScan(false));
        long secondId=count("SELECT id FROM media WHERE name='s2.png'");
        db.setRating(secondId,4);
        // The generation, count, first and last ID and modification times are all unchanged.
        MockRow second=provider.images.set(1,third);
        assertTrue("System picker replaced one item",scanner.needsScan(false));
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        assertFalse(scanner.needsScan(true));
        assertTrue(db.getMedia(secondId).offline);
        assertEquals(4,db.getMedia(secondId).rating);
        assertEquals(1,count("SELECT COUNT(*) FROM media WHERE name='s3.png' AND offline=0"));
        provider.images.set(1,second);
        assertTrue(scanner.needsScan(false));
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        assertFalse(db.getMedia(secondId).offline);
        assertEquals(4,db.getMedia(secondId).rating);
        assertEquals(1,count("SELECT COUNT(*) FROM media WHERE name='s3.png' AND offline=1"));
        assertEquals(3,count("SELECT COUNT(*) FROM media WHERE offline=0"));
        assertFalse(scanner.needsScan(false));
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void unrestrictedOrFullImageAccessDoesNotReadAllImageIdsForAChangeCheck() throws Exception {
        FakeMediaStoreProvider provider=limitedSelection();
        var app=Shadows.shadowOf((Application)context);
        MediaScanner scanner=new MediaScanner(context,db);
        app.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        scanner.volumeState("external_primary");
        assertEquals(0,provider.fullIdCursorIterations);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        try {
            scanner.volumeState("external_primary");
            assertEquals(0,provider.fullIdCursorIterations);
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed=false;
        }
        scanner.volumeState("external_primary");
        assertEquals(4,provider.fullIdCursorIterations);
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void changedOrInterruptedPickerScanCannotPublishAStaleCheckpoint() throws Exception {
        FakeMediaStoreProvider provider=limitedSelection();
        MockRow third=provider.images.remove(2);
        MediaScanner scanner=new MediaScanner(context,db);
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        MockRow second=provider.images.set(1,third);
        List<String> errors=new ArrayList<>();
        MediaScanner.Callback expectError=new MediaScanner.Callback(){
            @Override public void onProgress(int done,int total){}
            @Override public void onDone(int found){fail("Published stale scope");}
            @Override public void onError(String message){errors.add(message);}
        };
        provider.afterImageQuery=()->provider.images.set(1,second);
        scanner.scan(false,Collections.emptySet(),expectError);
        assertEquals(1,errors.size());
        assertTrue(errors.get(0),errors.get(0).contains("范围已变化"));
        assertTrue(scanner.needsScan(false));
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        assertFalse(scanner.needsScan(false));

        provider.images.set(1,third);
        provider.afterImageQuery=()->scanner.cancelled=true;
        scanner.scan(false,Collections.emptySet(),expectError);
        assertEquals(2,errors.size());
        assertTrue(errors.get(1),errors.get(1).contains("暂停"));
        scanner.cancelled=false;
        provider.images.set(1,second);
        assertTrue(scanner.needsScan(false));
        scanner.scan(false,Collections.emptySet(),REQUIRE_SCAN);
        assertFalse(scanner.needsScan(false));
        assertEquals(3,count("SELECT COUNT(*) FROM media WHERE offline=0"));
        assertEquals(1,count("SELECT COUNT(*) FROM media WHERE name='s2.png' AND offline=0"));
        assertEquals(0,count("SELECT COUNT(*) FROM media WHERE name='s3.png' AND offline=0"));

        provider.failImageIds=true;
        scanner.scan(false,Collections.emptySet(),expectError);
        assertEquals(3,errors.size());
        assertTrue(errors.get(2),errors.get(2).contains("无法核对"));
        assertEquals(3,count("SELECT COUNT(*) FROM media WHERE offline=0"));
        provider.failImageIds=false;
        assertFalse(scanner.needsScan(false));
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void limitedVideoAndMultiBlockImageSelectionsTrackExactMembership() throws Exception {
        FakeMediaStoreProvider provider=limitedSelection();
        MediaScanner scanner=new MediaScanner(context,db);
        assertTrue(MediaScanner.limitedSelection(context));
        provider.images.clear();
        for(long i=0;i<1025;i++)
            provider.images.add(new MockRow(10_000_000_000L+i*2,"", "",0,0,10));
        String first=scanner.volumeState("external_primary").version;
        assertFalse(first.contains("10000000000"));
        MockRow prior=provider.images.set(511,new MockRow(10_000_001_023L,"","",0,0,10));
        assertNotEquals(first,scanner.volumeState("external_primary").version);
        provider.images.set(511,prior);
        assertEquals(first,scanner.volumeState("external_primary").version);
        provider.images.set(1024,new MockRow(10_000_002_049L,"","",0,0,10));
        assertNotEquals(first,scanner.volumeState("external_primary").version);

        var app=Shadows.shadowOf((Application)context);
        app.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        provider.selectedVideo=81;
        String video=scanner.volumeState("external_primary").version;
        provider.selectedVideo=82;
        assertNotEquals(video,scanner.volumeState("external_primary").version);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VIDEO);
        assertFalse(MediaScanner.limitedSelection(context));
        String full=scanner.volumeState("external_primary").version;
        provider.selectedVideo=83;
        assertEquals(full,scanner.volumeState("external_primary").version);
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void staleMediaStoreIdsCannotReopenUnreadableFiles() throws Exception {
        File root = new File(context.getFilesDir(), "stale-" + UUID.randomUUID());
        File dir = new File(root, "Pictures/Stale");
        assertTrue(dir.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed = true;
        FakeMediaStoreProvider provider = new FakeMediaStoreProvider();
        ShadowContentResolver.registerProviderInternal("media", provider);
        Uri collection = MediaStore.Images.Media.getContentUri("external_primary");
        MediaScanner.Callback cb = new MediaScanner.Callback() {
            @Override public void onProgress(int done, int total) {}
            @Override public void onDone(int found) {}
            @Override public void onError(String message) { fail(message); }
        };
        try {
            // Exercise both the sequential and the parallel readability checks.
            for (int size : new int[]{1, 16}) {
                provider.images.clear();
                for (int i = 1; i <= size; i++) {
                    File file = new File(dir, "p" + i + ".png");
                    Files.write(file.toPath(), new byte[]{1, 2, (byte) i});
                    assertTrue(file.setLastModified(1_700_000_000_000L));
                    provider.images.add(new MockRow(i, file.getName(), "Pictures/Stale/",
                            file.length(), file.lastModified() / 1000L, 10));
                }
                MediaScanner scanner = new MediaScanner(context, db);
                assertEquals(size, scanner.scanCollection(collection, false, "primary", 0, 1, cb));
                long id = count("SELECT id FROM media WHERE name='p1.png'");
                db.setRating(id, 4);
                File missing = new File(dir, "p1.png");
                assertTrue(missing.delete());
                assertEquals(size - 1, scanner.scanCollection(collection, false, "primary", 0, 2, cb));
                assertTrue(db.getMedia(id).offline);
                scanner.scanCollection(collection, false, "primary", 10, 3, cb);
                assertTrue(db.getMedia(id).offline);
                Files.write(missing.toPath(), new byte[]{1, 2, 1});
                assertTrue(missing.setLastModified(1_700_000_000_000L));
                scanner.scanCollection(collection, false, "primary", 0, 4, cb);
                assertFalse(db.getMedia(id).offline);
                assertEquals(4, db.getMedia(id).rating);
                assertEquals(size, count("SELECT COUNT(*) FROM media WHERE offline=0"));
            }
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed = false;
        }
    }

    @Test
    @Config(shadows = {GalleryScanUiTest.MediaState.class, TrashDeletionTest.PermissionEnvironment.class})
    public void fastRefreshGuardrailsSkipOnPureAddAndFallbackOnDeleteOrOfflineOrSkipped() throws Exception {
        File root = new File(context.getFilesDir(), "v9-guard-" + UUID.randomUUID());
        File dir = new File(root, "Pictures/Guard");
        assertTrue(dir.mkdirs());
        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed = true;

        FakeMediaStoreProvider provider = new FakeMediaStoreProvider();
        ShadowContentResolver.registerProviderInternal("media", provider);
        GalleryScanUiTest.MediaState.version = "v9-guard";
        GalleryScanUiTest.MediaState.generation = 10;

        MediaScanner.Callback cb = new MediaScanner.Callback() {
            @Override public void onProgress(int done, int total) {}
            @Override public void onDone(int found) {}
            @Override public void onError(String message) { fail(message); }
        };

        try {
            // Seed 100 online images at generation 10
            for (int i = 1; i <= 100; i++) {
                File f = new File(dir, "img-" + i + ".png");
                Files.write(f.toPath(), new byte[]{1, 2, 3, (byte) i});
                provider.images.add(new MockRow(i, f.getName(), "Pictures/Guard/", f.length(), f.lastModified() / 1000L, 10));
            }
            Uri imagesUri = MediaStore.Images.Media.getContentUri("external_primary");
            MediaScanner init = new MediaScanner(context, db);
            init.scanCollection(imagesUri, false, "primary", 0, 100L, cb, null);
            assertEquals(100, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=0"));
            assertEquals(1L, init.fullReconcileRuns);
            assertEquals(0L, init.fastReconcileSkips);

            // Scenario A: 100 online, 0 offline; external adds 3 new images (0 deletions) -> MUST hit fast path!
            for (int i = 101; i <= 103; i++) {
                File f = new File(dir, "img-" + i + ".png");
                Files.write(f.toPath(), new byte[]{4, 5, 6, (byte) i});
                provider.images.add(new MockRow(i, f.getName(), "Pictures/Guard/", f.length(), f.lastModified() / 1000L, 11));
            }
            provider.fullIdCursorIterations = 0;
            MediaScanner scenarioA = new MediaScanner(context, db);
            scenarioA.scanCollection(imagesUri, false, "primary", 10, 101L, cb, new LinkedHashSet<>());
            assertEquals(1L, scenarioA.fastReconcileSkips);
            assertEquals(0L, scenarioA.fullReconcileRuns);
            assertEquals("Fast path must not iterate _id cursor", 0, provider.fullIdCursorIterations);
            assertEquals(103, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=0"));
            assertEquals(0, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=1"));

            // Scenario B: external simultaneously deletes 2 (ids 10 & 20) AND adds 3 (ids 104..106) -> 106 != 104 -> MUST fallback!
            provider.images.removeIf(r -> r.id == 10 || r.id == 20);
            for (int i = 104; i <= 106; i++) {
                File f = new File(dir, "img-" + i + ".png");
                Files.write(f.toPath(), new byte[]{7, 8, 9, (byte) i});
                provider.images.add(new MockRow(i, f.getName(), "Pictures/Guard/", f.length(), f.lastModified() / 1000L, 12));
            }
            provider.fullIdCursorIterations = 0;
            MediaScanner scenarioB = new MediaScanner(context, db);
            scenarioB.scanCollection(imagesUri, false, "primary", 11, 102L, cb, new LinkedHashSet<>());
            assertEquals(0L, scenarioB.fastReconcileSkips);
            assertEquals(1L, scenarioB.fullReconcileRuns);
            assertEquals(104, provider.fullIdCursorIterations);
            assertEquals(104, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=0"));
            assertEquals(2, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=1"));

            // Scenario C1: localOffline > 0 (the 2 offline rows remain) -> MUST fallback even on pure add!
            File f107 = new File(dir, "img-107.png");
            Files.write(f107.toPath(), new byte[]{1, 1, 1});
            provider.images.add(new MockRow(107, f107.getName(), "Pictures/Guard/", f107.length(), f107.lastModified() / 1000L, 13));
            MediaScanner scenarioC1 = new MediaScanner(context, db);
            scenarioC1.scanCollection(imagesUri, false, "primary", 12, 103L, cb, new LinkedHashSet<>());
            assertEquals(0L, scenarioC1.fastReconcileSkips);
            assertEquals(1L, scenarioC1.fullReconcileRuns);

            // Clear offline rows to test Scenario C2: skippedInIncremental > 0 (e.g., unreadable/trash row in incremental)
            db.getWritableDatabase().execSQL("DELETE FROM media WHERE offline=1");
            assertEquals(0, count("SELECT COUNT(*) FROM media WHERE offline=1"));
            provider.images.add(new MockRow(108, "missing-unreadable.png", "Pictures/Guard/", 123, 1000L, 14));
            MediaScanner scenarioC2 = new MediaScanner(context, db);
            scenarioC2.scanCollection(imagesUri, false, "primary", 13, 104L, cb, new LinkedHashSet<>());
            assertEquals(0L, scenarioC2.fastReconcileSkips);
            assertEquals(1L, scenarioC2.fullReconcileRuns);
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed = false;
        }
    }

    @Test
    @Config(shadows = {TrashDeletionTest.PermissionEnvironment.class})
    public void unchangedScanDirectoriesUsesZeroWriteTransactionsAndNoRepeatedAncestorNomediaWalks() throws Exception {
        File root = new File(context.getFilesDir(), "v9-dirs-" + UUID.randomUUID());
        File d1 = new File(root, "Pictures/A/Sub1");
        File d2 = new File(root, "Pictures/A/Sub2");
        File d3 = new File(root, "Pictures/B/Deep/Leaf");
        File hidden = new File(root, "Pictures/Hidden/Child");
        for (File d : new File[]{d1, d2, d3, hidden}) assertTrue(d.mkdirs());
        assertTrue(new File(root, "Pictures/Hidden/.nomedia").createNewFile());
        Files.write(new File(hidden, "skip.png").toPath(), new byte[]{1, 2, 3});
        for (int i = 0; i < 15; i++) {
            Files.write(new File(d1, "a-" + i + ".png").toPath(), new byte[]{1, 2, (byte) i});
            Files.write(new File(d2, "b-" + i + ".png").toPath(), new byte[]{3, 4, (byte) i});
            Files.write(new File(d3, "c-" + i + ".png").toPath(), new byte[]{5, 6, (byte) i});
        }

        ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        TrashDeletionTest.PermissionEnvironment.allowed = true;
        MediaScanner.Callback cb = new MediaScanner.Callback() {
            @Override public void onProgress(int done, int total) {}
            @Override public void onDone(int found) {}
            @Override public void onError(String message) { fail(message); }
        };

        try {
            // First full local scan indexes all 45 visible images and skips hidden subtree.
            MediaScanner first = new MediaScanner(context, db);
            int added = new ScanDirectories(first).full(Collections.singleton("primary"), cb);
            assertEquals(45, added);
            assertEquals(45, count("SELECT COUNT(*) FROM media WHERE deleted=0 AND offline=0"));
            assertEquals(0, count("SELECT COUNT(*) FROM media WHERE name='skip.png'"));
            assertEquals("Only root volume should perform ancestor .nomedia walk", 1L, first.directoryAncestorChecks);
            assertEquals(3L, first.directoryWriteTransactions);

            // Second unchanged full local scan MUST execute 0 write transactions and trigger 0 media writes!
            SQLiteDatabase sql = db.getWritableDatabase();
            sql.execSQL("CREATE TRIGGER v9_forbid_media_insert BEFORE INSERT ON media BEGIN SELECT RAISE(ABORT,'unexpected insert'); END");
            sql.execSQL("CREATE TRIGGER v9_forbid_media_update BEFORE UPDATE ON media BEGIN SELECT RAISE(ABORT,'unexpected update'); END");
            try {
                MediaScanner second = new MediaScanner(context, db);
                int changed = new ScanDirectories(second).full(Collections.singleton("primary"), cb);
                assertEquals(0, changed);
                assertEquals(0L, second.directoryWriteTransactions);
                assertEquals(1L, second.directoryAncestorChecks);
            } finally {
                sql.execSQL("DROP TRIGGER IF EXISTS v9_forbid_media_insert");
                sql.execSQL("DROP TRIGGER IF EXISTS v9_forbid_media_update");
            }
        } finally {
            TrashDeletionTest.PermissionEnvironment.allowed = false;
        }
    }

    @Test
    public void folderRulesMatcherIsBitForBitEquivalentToSqlRefresh() {
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('PRIMARY','Pictures/Private','exclude')");
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('primary','Pictures/DirectOnly','exclude_direct')");
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('sdcard','Anime','include')");
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('sdcard','Anime/NSFW','exclude')");
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('usb','','exclude_direct')");

        String[][] samples = {
                {"primary", "", "root.jpg"},
                {"primary", "", ".rootdot.jpg"},
                {"primary", "Pictures/Private/", "p1.jpg"},
                {"primary", "Pictures/Private/Sub/", "p2.jpg"},
                {"primary", "Pictures/Private_2/", "p3.jpg"},
                {"primary", "Pictures/DirectOnly/", "d1.jpg"},
                {"primary", "Pictures/DirectOnly/Child/", "d2.jpg"},
                {"primary", "Pictures/.hidden/", "h1.jpg"},
                {"primary", ".tophidden/Sub/", "h2.jpg"},
                {"primary", "Pictures/Normal/", ".dotfile.jpg"},
                {"primary", "Pictures/Normal/", "normal.jpg"},
                {"SDCARD", "Anime/", "s1.jpg"},
                {"sdcard", "Anime/Sub/", "s2.jpg"},
                {"sdcard", "Anime/NSFW/", "s3.jpg"},
                {"sdcard", "Anime/NSFW/Sub/", "s4.jpg"},
                {"sdcard", "Other/", "s5.jpg"},
                {"sdcard", "", "s6.jpg"},
                {"usb", "", "u1.jpg"},
                {"usb", "Sub/", "u2.jpg"}
        };

        List<Models.MediaItem> items = new ArrayList<>();
        for (int i = 0; i < samples.length; i++) {
            Models.MediaItem m = new Models.MediaItem();
            m.uri = "content://matcher-test/" + i;
            m.volume = samples[i][0];
            m.relativePath = samples[i][1];
            m.name = samples[i][2];
            m.id = db.upsertMedia(m);
            items.add(m);
        }

        boolean[] flags = {false, true};
        for (boolean dotDirs : flags) {
            for (boolean dotFiles : flags) {
                FolderRules.settings(context).edit()
                        .putBoolean(FolderRules.DOT_DIRECTORIES, dotDirs)
                        .putBoolean(FolderRules.DOT_FILES, dotFiles)
                        .commit();
                FolderRules.refresh(context, sql, null);
                FolderRules.Matcher matcher = FolderRules.Matcher.load(context, db.getReadableDatabase());

                for (Models.MediaItem m : items) {
                    int sqlExcluded = (int) count("SELECT excluded FROM media WHERE id=" + m.id);
                    int memExcluded = matcher.isExcluded(m.volume, m.relativePath, FolderUtils.normalize(m.relativePath), m.name) ? 1 : 0;
                    assertEquals("Mismatch for vol=" + m.volume + " rel=" + m.relativePath + " name=" + m.name
                            + " dotDirs=" + dotDirs + " dotFiles=" + dotFiles, sqlExcluded, memExcluded);
                }
            }
        }
    }

    @Test
    public void singlePassExifAndGpsBatchedCommitAndZeroSecondPassReads() throws Exception {
        Shadows.shadowOf((Application) context).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
        assertTrue(GpsPresence.allowed(context));

        File dir = new File(context.getCacheDir(), "v9-exif-gps-" + UUID.randomUUID());
        assertTrue(dir.mkdirs());
        int total = 20;
        List<Long> ids = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            File file = new File(dir, "photo-" + i + ".jpg");
            try (InputStream in = getClass().getResourceAsStream("/iptc.jpg")) {
                assertNotNull(in);
                Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            ExifInterface ex = new ExifInterface(file);
            for (String key : new String[]{
                    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF}) {
                ex.setAttribute(key, null);
            }
            ex.setAttribute(ExifInterface.TAG_MAKE, "AnimeCam");
            ex.setAttribute(ExifInterface.TAG_MODEL, "Shelf-" + i);
            if (i % 2 == 0) ex.setLatLong(35.6895, 139.6917);
            ex.saveAttributes();

            Models.MediaItem m = new Models.MediaItem();
            m.uri = Uri.fromFile(file).toString();
            m.path = file.getAbsolutePath();
            m.name = file.getName();
            m.volume = "primary";
            m.relativePath = "ExifGps/";
            m.mime = "image/jpeg";
            m.size = file.length();
            m.dateModified = file.lastModified();
            m.id = db.upsertMedia(m);
            ids.add(m.id);
        }

        MediaScanner.Callback cb = new MediaScanner.Callback() {
            @Override public void onProgress(int done, int totalItems) {}
            @Override public void onDone(int found) {}
            @Override public void onError(String message) { fail(message); }
        };

        // Pass 1: 20 new JPEGs -> single open per image (dimensions + EXIF + GPS + JPEG IPTC), 1 batched write transaction!
        MediaScanner first = new MediaScanner(context, db);
        first.scanMetadata(cb);
        assertEquals("Each new JPEG should be opened exactly once for dims+EXIF+GPS+IPTC", total, first.mediaOpenCount.get());
        assertEquals("All 20 images in one 128-row page should commit in 1 transaction", 1L, first.exifWriteTransactions);
        assertEquals(total, count("SELECT COUNT(*) FROM media WHERE metadata_done=1"));
        assertEquals(10, count("SELECT COUNT(*) FROM media WHERE gps_present=1"));
        assertEquals(10, count("SELECT COUNT(*) FROM media WHERE gps_present=0"));
        assertEquals(total, count("SELECT COUNT(*) FROM media WHERE camera_make='AnimeCam'"));
        assertTrue("Embedded IPTC tags should be imported", count("SELECT COUNT(*) FROM media_tags") >= total * 2L);

        // Pass 2: Already scanned -> 0 opens, 0 GPS queries, 0 EXIF write transactions!
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.execSQL("UPDATE media SET gps_present=NULL");
        sql.execSQL("CREATE TRIGGER v9_forbid_media_update_2 BEFORE UPDATE ON media BEGIN SELECT RAISE(ABORT,'unexpected media update on pass 2'); END");
        try {
            MediaScanner second = new MediaScanner(context, db);
            second.scanMetadata(cb);
            assertEquals(0L, second.mediaOpenCount.get());
            assertEquals(0L, second.exifWriteTransactions);
        } finally {
            sql.execSQL("DROP TRIGGER IF EXISTS v9_forbid_media_update_2");
        }
        assertEquals(total,count("SELECT COUNT(*) FROM media WHERE gps_present IS NULL"));
        new MediaScanner(context,db).scanGps(cb);
        assertEquals(10,count("SELECT COUNT(*) FROM media WHERE gps_present=1"));
        assertEquals(10,count("SELECT COUNT(*) FROM media WHERE gps_present=0"));
    }

    private long count(String sql) {
        try (Cursor c = db.getReadableDatabase().rawQuery(sql, null)) {
            assertTrue(c.moveToFirst());
            return c.getLong(0);
        }
    }
}
