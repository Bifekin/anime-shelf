package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import org.robolectric.Shadows;

/** Supply a valid PNG instead of Robolectric's unreadable stream for a synthetic content URI. */
final class ThumbnailInputs {
    private static final byte[] PNG=Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    static void register(Context context,String... uris){
        var resolver=Shadows.shadowOf(context.getContentResolver());
        for(String uri:uris)resolver.registerInputStreamSupplier(Uri.parse(uri),()->new ByteArrayInputStream(PNG));
    }
}
