package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import org.robolectric.shadows.ShadowContentResolver;

/** Network search fixture with separate provider metadata and library rows. */
final class OnlineDocumentFixture extends ContentProvider {
    private final File file;
    long bytes,modified;
    int queries,opens;
    boolean available=true, partial, pending, trashed, unsupported;
    String directory="Pictures/";

    OnlineDocumentFixture(Context c,Uri uri,File file) {
        this.file=file;
        bytes=file.length();
        modified=file.lastModified();
        var info=new ProviderInfo();
        info.authority=uri.getAuthority();
        attachInfo(c,info);
        ShadowContentResolver.registerProviderInternal(info.authority,this);
    }

    @Override public boolean onCreate(){return true;}
    @Override public ParcelFileDescriptor openFile(Uri ignored,String mode)throws FileNotFoundException {
        if(!"r".equals(mode))throw new AssertionError();
        if(!available)throw new FileNotFoundException();
        opens++;
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri,String[] projection,String filter,String[] args,String order) {
        queries++;
        if(unsupported)throw new IllegalArgumentException("provider exposes streams only");
        var result=new MatrixCursor(projection);
        if(!available)return result;
        var row=result.newRow();
        for(String column:projection) {
            if(OpenableColumns.SIZE.equals(column))row.add(bytes);
            else if(DocumentsContract.Document.COLUMN_LAST_MODIFIED.equals(column))row.add(partial?null:modified);
            else if(MediaStore.MediaColumns.DATE_MODIFIED.equals(column))row.add(partial?null:modified/1000);
            else if(MediaStore.MediaColumns.IS_PENDING.equals(column))row.add(pending?1:0);
            else if(MediaStore.MediaColumns.IS_TRASHED.equals(column))row.add(trashed?1:0);
            else if(MediaStore.MediaColumns.RELATIVE_PATH.equals(column))row.add(directory);
            else row.add(null);
        }
        return result;
    }

    @Override public String getType(Uri u){return "image/jpeg";}
    @Override public Uri insert(Uri u,ContentValues v){throw new AssertionError();}
    @Override public int delete(Uri u,String s,String[] a){throw new AssertionError();}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new AssertionError();}
}
