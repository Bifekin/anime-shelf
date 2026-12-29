package com.animeshelf.app.imagesearch;

import android.content.ClipData;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ImageSearchSharedQueryTest {
    @Test public void sharingAcceptsAStreamOrClipOnlyForImageContent() {
        Uri uri=Uri.parse("content://pictures/query");
        Intent send=new Intent(Intent.ACTION_SEND).setType("image/png");
        send.setClipData(ClipData.newRawUri("image",uri));
        assertEquals(uri,ImageSearchSharedQuery.incoming(send));
        send.putExtra(Intent.EXTRA_STREAM,uri);
        assertEquals(uri,ImageSearchSharedQuery.incoming(send));
        send.putExtra(Intent.EXTRA_STREAM,Uri.fromFile(new File("/path/image.png")));
        assertNull(ImageSearchSharedQuery.incoming(send));
        send.setType("text/plain");
        assertNull(ImageSearchSharedQuery.incoming(send));
    }

    @Test public void deepSearchOfGrantedShareUsesOnlyVisibleFilesInTheCurrentFolder() throws Exception {
        new com.animeshelf.app.ActivitySmokeTest().setup();
        Context app=RuntimeEnvironment.getApplication();
        Uri incoming=Uri.parse("content://pictures/external");
        byte[] plain;
        try(var input=getClass().getResourceAsStream("/plain.jpg")){
            assertNotNull(input);plain=input.readAllBytes();
        }
        Shadows.shadowOf(app.getContentResolver()).registerInputStreamSupplier(incoming,()->new ByteArrayInputStream(plain));
        Intent intent=new Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM,incoming);
        Context granted=new ContextWrapper(app){
            @Override public int checkUriPermission(Uri value,int pid,int uid,int flags){
                return incoming.equals(value)?PackageManager.PERMISSION_GRANTED:PackageManager.PERMISSION_DENIED;
            }
        };
        Uri privateQuery=ImageSearchSharedQuery.persist(granted,ImageSearchSharedQuery.incoming(intent));
        var engine=new ImageSearchEngine(app);
        long first=0;
        for(int i=0;i<3;i++){
            File copy=File.createTempFile("external-"+i,".jpg",app.getCacheDir());
            Files.write(copy.toPath(),plain);
            var media=new com.animeshelf.app.Models.MediaItem();
            media.name=copy.getName();media.uri=Uri.fromFile(copy).toString();media.size=plain.length;
            media.volume="primary";media.relativePath=i==2?"Other/":"Scope/";
            media.width=24;media.height=36;media.dateModified=copy.lastModified();
            long id=engine.index.library.upsertMedia(media);
            if(i==0)first=id;
            if(i==1)engine.index.library.getWritableDatabase().execSQL("UPDATE media SET hidden=1 WHERE id="+id);
        }
        var scope=new com.animeshelf.app.LibraryQuery();scope.mode="folder";scope.folder="primary|Scope";
        var result=engine.searchAll(privateQuery,0,null,scope,engine.index.coverage(scope),null,
                ImageSearchEngine.Depth.DEEP,()->false);
        assertEquals(1,result.size());assertEquals(first,result.get(0).media().id);
        assertEquals("文件内容一致",result.get(0).evidence());
        assertEquals("相同",result.get(0).badgeLabel());
        assertArrayEquals(plain,Files.readAllBytes(new File(privateQuery.getPath()).toPath()));
    }

    @Test public void persistsOnlyGrantedExternalContentInPrivateCache() throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        Uri uri=Uri.parse("content://pictures/query");
        byte[] source={8,6,7,5,3,0,9};
        Shadows.shadowOf(app.getContentResolver()).registerInputStreamSupplier(uri,()->new ByteArrayInputStream(source));
        Context denied=new ContextWrapper(app) {
            @Override public int checkUriPermission(Uri value,int pid,int uid,int flags) {
                return PackageManager.PERMISSION_DENIED;
            }
        };
        assertThrows(IOException.class,()->ImageSearchSharedQuery.persist(denied,uri));
        Context granted=new ContextWrapper(app) {
            @Override public int checkUriPermission(Uri value,int pid,int uid,int flags) {
                return PackageManager.PERMISSION_GRANTED;
            }
        };
        Uri cached=ImageSearchSharedQuery.persist(granted,uri);
        File saved=new File(cached.getPath());
        assertArrayEquals(source,Files.readAllBytes(saved.toPath()));
        assertEquals(new File(app.getCacheDir(),"image-search-share").getCanonicalFile(),saved.getParentFile().getCanonicalFile());
        Uri internal=Uri.parse("content://"+app.getPackageName()+".share/media/1/1");
        assertThrows(IOException.class,()->ImageSearchSharedQuery.persist(granted,internal));
    }
}
