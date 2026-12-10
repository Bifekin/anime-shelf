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
