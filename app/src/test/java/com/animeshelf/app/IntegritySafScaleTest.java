package com.animeshelf.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.CursorWrapper;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Result;
import com.animeshelf.app.Integrity.Row;
import com.animeshelf.app.Integrity.State;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/** Directory cost only. In-process rows exclude Binder, physical I/O and the database scan. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegritySafScaleTest {
    private static final String AUTHORITY="scale.test", FOLDER="primary:Collection";
    private final LibraryDatabaseTest fixture=new LibraryDatabaseTest();
    private final Control control=new Control() {
        final CancellationSignal signal=new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };

    private static final class Listing extends ContentProvider {
        final Object[][] records;
        int queries, visited;

        Listing(int total) { records=new Object[total*2][]; }
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort) {
            queries++;
            var page=new MatrixCursor(columns,records.length);
            for (Object[] row:records) page.addRow(row);
            return new CursorWrapper(page) {
                @Override public boolean moveToNext() {
                    if (!super.moveToNext()) return false;
                    visited++;
                    return true;
                }
            };
        }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri,ContentValues values) { throw new AssertionError(); }
        @Override public int delete(Uri uri,String where,String[] args) { throw new AssertionError(); }
        @Override public int update(Uri uri,ContentValues values,String where,String[] args) { throw new AssertionError(); }
    }

    @Test public void stableDirectoryIsRevalidatedOncePerPageWithoutReadingBodies() throws Exception {
        fixture.setup();
        var resolver=fixture.context.getContentResolver();
        Uri tree=DocumentsContract.buildTreeDocumentUri(AUTHORITY,FOLDER);
        try {
            resolver.takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            for (int total:new int[]{1000,10000}) measure(tree,total);
        } finally {
            resolver.releasePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            fixture.close();
        }
    }

    private void measure(Uri tree,int total) throws Exception {
        String parent=DocumentsContract.buildDocumentUriUsingTree(tree,FOLDER).toString();
        var provider=new Listing(total);
        ShadowContentResolver.registerProviderInternal(AUTHORITY,provider);
        byte[] saved=XmpCodec.write(null,Set.of(),0,false);
        String hash=StorageAccess.hash(saved);
        Row[] images=new Row[total];
        for (int i=0;i<total;i++) {
            String name=i+".jpg", id=FOLDER+"/"+name;
            provider.records[2*i]=new Object[]{id,name,32L,17L,"image/jpeg"};
            provider.records[2*i+1]=new Object[]{FOLDER+"/"+i+".xmp",i+".xmp",saved.length,101L,"application/rdf+xml"};
            String photo=DocumentsContract.buildDocumentUriUsingTree(tree,id).toString();
            images[i]=new Row(i+1,"primary","Collection/",name,"",photo,parent,false,false,0,false,0,
                    "SAVED",hash,saved.length,101,1,"",32,17);
        }
        int width=IntegrityScan.WIDTH;
        long start=System.nanoTime();
        try (var disk=new IntegrityDisk(fixture.context,control,id->true)) {
            for (int offset=0;offset<total;offset+=width) {
                int size=Math.min(total-offset,width);
                long[] ids=new long[size];
                Map<Long,Row> rows=new HashMap<>();
                var results=new Result[size];
                for (int n=0;n<size;n++) {
                    Row image=images[offset+n];
                    ids[n]=image.id();
                    rows.put(image.id(),image);
                    results[n]=disk.inspect(image,Set::of);
                }
                disk.verifyPage(ids,rows,results);
                for (Result result:results) assertEquals(State.UNCHANGED,result.state());
                disk.finishPage();
            }
            long elapsed=(System.nanoTime()-start)/1_000_000;
            int expected=1+(total+width-1)/width;
            assertEquals(expected,provider.queries);
            assertEquals(expected,disk.listings());
            assertEquals(expected*2*total,provider.visited);
            assertEquals(total,disk.files());
            assertEquals(0,disk.reads());
            System.out.println("INTEGRITY saf "+total+" ms="+elapsed+" listings="+provider.queries
                    +" rows="+provider.visited+" reads="+disk.reads());
        }
    }
}
