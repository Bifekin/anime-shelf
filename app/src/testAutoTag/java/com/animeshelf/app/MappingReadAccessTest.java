package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
public class MappingReadAccessTest {
    private static final String IMAGES="content://media/external_primary/images/media/";
    private final Application app=RuntimeEnvironment.getApplication();

    @Before public void setup(){
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    @After public void reset(){TrashDeletionTest.PermissionEnvironment.allowed=false;}

    @Test public void fullGrantDoesNotQueryTheMediaCollectionAndRevocationInvalidatesResults(){
        SelectedImages provider=new SelectedImages();
        ShadowContentResolver.registerProviderInternal("media",provider);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var access=new MappingReadAccess(app);
        var input=Map.of(3L,IMAGES+"1",4L,"content://media/external_primary/video/media/2",
                5L,IMAGES+"bad",6L,"content://unknown/image/3",7L,"offline:unavailable");
        assertEquals(Set.of(3L),access.readable(input));
        assertEquals(0,provider.calls);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        assertFalse(access.current());
        assertTrue(access.readable(input).isEmpty());
        assertTrue(new MappingReadAccess(app).readable(input).isEmpty());
        TrashDeletionTest.PermissionEnvironment.allowed=true;
        assertEquals(Set.of(3L),new MappingReadAccess(app).readable(input));
        assertEquals(0,provider.calls);
    }

    @Test @Config(sdk=29) public void legacyReadPermissionStillApplies(){
        var input=Map.of(11L,IMAGES+"100");
        assertTrue(new MappingReadAccess(app).readable(input).isEmpty());
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE);
        assertEquals(Set.of(11L),new MappingReadAccess(app).readable(input));
    }

    @Test public void checksOnlyRequestedProviderIdsAndDetectsReselectionEvenWhenFlagsDoNotChange(){
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        SelectedImages provider=new SelectedImages();
        ShadowContentResolver.registerProviderInternal("media",provider);
        var input=Map.of(900L,IMAGES+"2",901L,IMAGES+"1",902L,IMAGES+"1",
                903L,"content://media/sdcard/images/media/1");
        var access=new MappingReadAccess(app);
        assertEquals(Set.of(901L,902L),access.readable(input));
        assertEquals(2,provider.calls);
        provider.allowedId=2;
        assertTrue(access.current());
        assertEquals(Set.of(900L),access.readable(input));
        provider.allowedId=-1;
        assertTrue(access.readable(input).isEmpty());
    }

    private static final class SelectedImages extends ContentProvider {
        int allowedId=1,calls;
        @Override public boolean onCreate(){return true;}
        @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
            calls++;
            assertArrayEquals(new String[]{"_id"},columns);
            assertTrue(where.startsWith("_id IN ("));
            if(allowedId<0)throw new SecurityException("revoked");
            if("sdcard".equals(uri.getPathSegments().get(0))){
                assertArrayEquals(new String[]{"1"},args);
                return null;
            }
            assertEquals(Set.of("1","2"),Set.of(args));
            MatrixCursor rows=new MatrixCursor(columns);
            rows.addRow(new Object[]{allowedId});
            rows.addRow(new Object[]{900});
            return rows;
        }
        @Override public String getType(Uri uri){return "image/png";}
        @Override public Uri insert(Uri uri,ContentValues values){return null;}
        @Override public int delete(Uri uri,String where,String[] args){return 0;}
        @Override public int update(Uri uri,ContentValues values,String where,String[] args){return 0;}
    }

    @Test public void filesMustStillExistAndBeReadable()throws Exception{
        File image=File.createTempFile("mapped-", ".png",app.getCacheDir());
        var access=new MappingReadAccess(app);
        var input=Map.of(1L,Uri.fromFile(image).toString(),2L,Uri.fromFile(app.getCacheDir()).toString(),
                3L,"file://other"+image.getPath());
        assertEquals(Set.of(1L),access.readable(input));
        assertTrue(image.delete());
        assertTrue(access.readable(input).isEmpty());
    }

    @Test public void treePermissionIsBoundToTheProviderAndDirectoryAndCanBeRevoked(){
        Uri tree=DocumentsContract.buildTreeDocumentUri("photos","primary:Art");
        Uri other=DocumentsContract.buildTreeDocumentUri("other","primary:Art");
        var input=Map.of(12L,DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Art/a.png").toString(),
                13L,DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Artist/b.png").toString(),
                14L,DocumentsContract.buildDocumentUriUsingTree(other,"primary:Art/a.png").toString(),
                15L,DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Art/../secret.png").toString());
        app.getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        var access=new MappingReadAccess(app);
        assertEquals(Set.of(12L),access.readable(input));
        app.getContentResolver().releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertFalse(access.current());
        assertTrue(access.readable(input).isEmpty());
        assertTrue(new MappingReadAccess(app).readable(input).isEmpty());
    }
}
