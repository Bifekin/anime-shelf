package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Present only in the old-ID transition package. */
public final class HandoffProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) { return null; }
    @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri,String selection,String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri,ContentValues values,String selection,String[] args) { throw new UnsupportedOperationException(); }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        var c = getContext();
        try {
            if (c == null || !"r".equals(mode) || !LibraryHandoff.isSource()
                    || Binder.getCallingUid() != c.getPackageManager().getPackageUid(LibraryHandoff.TARGET,0)
                    || !LibraryHandoff.TARGET.equals(getCallingPackage()) || !LibraryHandoff.checkPair(c)
                    || !LibraryHandoff.consume(uri)) throw new SecurityException("Invalid transfer");
            var pipe = ParcelFileDescriptor.createReliablePipe();
            new Thread(() -> {
                var stream = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);
                try {
                    HandoffStore.send(c,stream);
                } catch (Exception problem) {
                    try { pipe[1].closeWithError("Source transfer stopped"); } catch (IOException ignored) {}
                } finally {
                    try { stream.close(); } catch (IOException ignored) {}
                }
            }, "LibraryHandoff").start();
            return pipe[0];
        } catch (PackageManager.NameNotFoundException | IOException error) {
            throw new FileNotFoundException("Transfer unavailable");
        }
    }
}
