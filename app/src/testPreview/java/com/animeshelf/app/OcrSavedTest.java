package com.animeshelf.app;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Looper;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.security.AppLockManager;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, instrumentedPackages="com.animeshelf.app", shadows={
        OcrAccessTest.Stat.class, OcrSavedTest.Preview.class, OcrSavedTest.Details.class})
public class OcrSavedTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private static final String TERM = "@mio_01";
    private static final String TEXT = "🌸 署名 ＠Ｍｉｏ＿０１ · 00123";
    private Application app;
    private AppDatabase library;
    private OcrIndex cache;
    private MediaItem cover, member;
    private SearchEvidence evidence;

    @Before public void setup() throws Exception {
        app = OcrIndexTest.cleanApp();
        library = AppDatabase.get(app);
        OcrAccessTest.Stat.inode = 91;
        cover = image("cover.jpg");
        member = image("member.jpg");
        var sql = library.getWritableDatabase();
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(1,?,0,0)",
                new Object[]{cover.id});
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order) VALUES(?,1,0),(?,1,1)",
                new Object[]{cover.id, member.id});
        cover = library.getMedia(cover.id);
        member = library.getMedia(member.id);
        assertTrue(cover.stackId > 0);
        assertEquals(member.stackId,cover.stackId);
        cache = OcrIndex.get(app);
        save(TEXT);
        SearchSpec query = new SearchSpec();
        query.fields.clear();
        query.fields.add(GlobalSearch.Category.IMAGE_TEXT);
        query.term = TERM;
        var prepared = FeatureSearch.prepare(library,query,new CancellationSignal(),null);
        assertArrayEquals(new long[]{member.id},prepared.ocrIds());
        evidence = new SearchEvidence(library,query,BrowseIndexCache.revision(library),prepared,1);
    }

    @After public void close() {
        if (evidence != null) evidence.release();
        OcrAccessTest.Stat.opened = null;
        OcrIndexTest.closeApp(app);
    }

    private MediaItem image(String name) throws Exception {
        File file = files.newFile(name).getCanonicalFile();
        Files.write(file.toPath(),new byte[]{1,2,3});
        var item = new MediaItem();
        item.name = name;
        item.path = file.getPath();
        item.uri = Uri.fromFile(file).toString();
        item.mime = "image/jpeg";
        item.size = file.length();
        item.dateModified = file.lastModified();
        item.width = 128;
        item.height = 96;
        item.id = library.upsertMedia(item);
        return item;
    }

    private void save(String value) throws IOException {
        OcrAccessTest.Stat.opened = new File(member.path);
        cache.put(member,OcrAccess.check(app,member).stamp(),false,false,
                List.of(new OcrSession.Line(0,value,new RectF(.25f,.5f,.75f,.8f))));
    }

    @Test public void stackLinkTargetsRealMemberWithoutBorrowingItsText() throws Exception {
        var link = OcrSaved.resolve(app,cover,evidence);
        assertNotNull(link);
        assertNull(link.saved());
        assertEquals("",link.term());
        assertTrue(link.lines().isEmpty());
        assertEquals(member.id,link.sibling());
        assertNull(OcrSaved.resolve(app,cover,null));

        Details.opened = 0;
        var intent = new Intent(app,ViewerActivity.class).putExtra("ids",new long[]{cover.id});
        try (var host = Robolectric.buildActivity(ViewerActivity.class,intent).setup()) {
            var viewer = host.get();
            assertTrue(viewer.viewing(cover.id));
            viewer.openTextMember(cover.id,link.sibling());
            assertTrue(viewer.viewing(member.id));
            assertEquals(member.id,Details.opened);
        }
    }

    @Test public void highlightRetainsOriginalTextAndExactOriginalOffsets() throws Exception {
        var result = OcrSaved.resolve(app,member,evidence);
        assertEquals(0,result.sibling());
        assertEquals(TERM,result.term());
        assertEquals(TEXT,result.lines().get(0).text());
        assertEquals(.25f,result.lines().get(0).box().left,.00002f);
        int color = 0xffab52c2;
        var highlighted = (Spanned)OcrSaved.mark(TEXT,result.term(),color);
        assertEquals(TEXT,highlighted.toString());
        var marks = highlighted.getSpans(0,highlighted.length(),ForegroundColorSpan.class);
        assertEquals(1,marks.length);
        assertEquals(color,marks[0].getForegroundColor());
        assertEquals("＠Ｍｉｏ＿０１",TEXT.substring(highlighted.getSpanStart(marks[0]),highlighted.getSpanEnd(marks[0])));
        assertSame(TEXT,OcrSaved.mark(TEXT,"@mio01",color));
        var plain = OcrSaved.resolve(app,member,null);
        assertTrue(plain.lines().isEmpty());
        assertTrue(plain.term().isEmpty());
        assertEquals(cache.entry(member.id),plain.saved());
    }

    @Test public void replacingResultEvenWithIdenticalTextRevokesBothMemberAndLink() throws Exception {
        save(TEXT);
        assertNull(OcrSaved.resolve(app,cover,evidence));
        assertNull(OcrSaved.resolve(app,member,evidence));
        assertNotNull(OcrSaved.resolve(app,member,null));
    }

    @Test public void independentCatalogChangeCannotObscureTheVerifiedCurrentLine() throws Exception {
        library.setFavorite(cover.id, true);
        assertThrows(IllegalStateException.class, evidence::check);
        var result = OcrSaved.resolve(app,member,evidence);
        assertEquals(TEXT,result.lines().get(0).text());
        assertEquals(TERM,result.term());
        evidence.release();
        assertNull(OcrSaved.resolve(app,member,evidence));
    }

    @Test public void oldSearchCannotCrossClearOrRecreatedCache() throws Exception {
        OcrIndex.clearAll(app);
        assertNull(OcrSaved.resolve(app,cover,evidence));
        assertNull(OcrSaved.resolve(app,member,evidence));
        cache = OcrIndex.get(app);
        save(TEXT);
        assertNull(OcrSaved.resolve(app,member,evidence));
        assertNull(OcrSaved.resolve(app,cover,evidence));
    }

    @Test public void replacedSourceAndLockedAppHideCachedContent() throws Exception {
        OcrAccessTest.Stat.inode++;
        assertNull(OcrSaved.resolve(app,member,null));
        assertNull(OcrSaved.resolve(app,cover,evidence));
        OcrAccessTest.Stat.inode--;
        AppLockManager.enablePin(app,"7391");
        try {
            AppLockManager.lockNow();
            assertThrows(IOException.class, () -> OcrSaved.resolve(app,member,null));
            assertThrows(IllegalStateException.class, () -> OcrSaved.resolve(app,cover,evidence));
        } finally { AppLockManager.disable(app); }
    }

    /** Isolate the viewer navigation endpoint and the comparison bitmap only. The real lookup,
     * access checks, session and cached Reader run. No SDK model is available in this test. */
    @Implements(value=MediaDetails.class,isInAndroidSdk=false)
    public static class Details {
        static long opened;
        @Implementation protected static void show(Activity owner,long id) { opened = id; }
    }

    @Implements(value=OcrDecoder.class,isInAndroidSdk=false)
    public static class Preview {
        static int edge;
        @Implementation protected static OcrDecoder.Frame decode(Context c,OcrAccess access,RectF area,int maxEdge) {
            edge = maxEdge;
            return new OcrDecoder.Frame(Bitmap.createBitmap(128,96,Bitmap.Config.ARGB_8888),
                    128,96,new RectF(0,0,1,1),"preview");
        }
    }

    private static class Callbacks implements OcrSession.Listener {
        String original, failure;
        int copies;
        @Override public void display(OcrDecoder.Frame frame,List<OcrSession.Line> lines) {
            original=OcrSession.original(lines);
            frame.recycle();
        }
        @Override public void failed(String message) { failure=message; }
        @Override public void copyVerified() { copies++; }
        void await(boolean verify) throws Exception {
            for (int i=0;i<500;i++) {
                shadowOf(Looper.getMainLooper()).idle();
                if (failure!=null || (verify ? copies>0 : original!=null)) return;
                Thread.sleep(10);
            }
            fail("No session callback");
        }
    }

    @Test public void cachedSessionUsesPreviewAndRechecksIdentityBeforeCopying() throws Exception {
        Preview.edge=0;
        var callbacks = new Callbacks();
        var session = new OcrSession(app,member,callbacks,cache.entry(member.id));
        try {
            session.submit(null,false,false);
            callbacks.await(false);
            assertNull(callbacks.failure);
            assertEquals(1280,Preview.edge);
            assertEquals(TEXT,callbacks.original);
            OcrAccessTest.Stat.inode++;
            session.verifyCopy();
            callbacks.await(true);
            assertEquals(0,callbacks.copies);
            assertNotNull(callbacks.failure);
            assertFalse(callbacks.failure.contains(TEXT));
        } finally { session.close(); }
    }
}
