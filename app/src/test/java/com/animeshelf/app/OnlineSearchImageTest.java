package com.animeshelf.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.RectF;
import android.net.Uri;
import android.provider.OpenableColumns;
import androidx.exifinterface.media.ExifInterface;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OnlineSearchImageTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final SearchHandoff.Target browser=new SearchHandoff.Target(OnlineSearchSite.SAUCE,"example.browser",8716);
    private OnlineSearchImage.Source source;
    private Models.MediaItem item;
    private File file;
    private Uri ticket;

    @Before public void setup() throws Exception {
        f.setup();
        file=new File(f.directory,"personal-title-383.jpg");
        Bitmap b=Bitmap.createBitmap(256,128,Bitmap.Config.ARGB_8888);
        for (int y=0;y<128;y++) for (int x=0;x<256;x++) b.setPixel(x,y,x<128?Color.RED:Color.BLUE);
        try(var stream=new FileOutputStream(file)) { assertTrue(b.compress(Bitmap.CompressFormat.JPEG,96,stream)); }
        finally { b.recycle(); }
        var exif=new ExifInterface(file);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION,"6");
        exif.setAttribute(ExifInterface.TAG_ARTIST,"private-artist");
        exif.setLatLong(21.875,109.5);
        exif.saveAttributes();
        item=new Models.MediaItem();
        item.name=file.getName();
        item.mime="image/jpeg";
        item.path=file.getAbsolutePath();
        item.uri=file.toURI().toASCIIString();
        item.dateModified=file.lastModified();
        item.size=file.length();
        item=f.db.getMedia(f.db.upsertMedia(item));
        source=OnlineSearchImage.Source.media(f.db.fileEpoch(),item);
    }

    @After public void close() {
        if (ticket!=null) SearchHandoff.revoke(f.context,ticket);
        f.close();
    }

    private OnlineSearchImage.Copy copy() throws Exception {
        return OnlineSearchImage.prepare(f.context,source,null);
    }

    @Test public void cropUsesUprightOriginalAndStripsExifWithoutEditingLibrary() throws Exception {
        byte[] raw=Files.readAllBytes(file.toPath());
        long stamp=file.lastModified();
        var xmp=new File(f.directory,"personal-title-383.xmp").toPath();
        Files.write(xmp,new byte[]{31,32,33});
        var full=copy();
        assertEquals(128,full.width());assertEquals(256,full.height());
        var selected=OnlineSearchImage.prepare(f.context,source,new RectF(0,0,1,.375f));
        assertEquals(128,selected.width());assertEquals(96,selected.height());
        var meta=new ExifInterface(new ByteArrayInputStream(selected.jpeg()));
        assertNull(meta.getLatLong());
        assertNull(meta.getAttribute(ExifInterface.TAG_ARTIST));
        assertNull(meta.getAttribute(ExifInterface.TAG_XMP));
        assertFalse(new String(selected.jpeg(),StandardCharsets.ISO_8859_1).contains("Exif"));
        Bitmap cropped=BitmapFactory.decodeByteArray(selected.jpeg(),0,selected.jpeg().length);
        for (int x : new int[]{0,64,127}) for(int y : new int[]{0,48,95}) {
            int pixel=cropped.getPixel(x,y);
            assertTrue(Color.red(pixel)>210 && Color.blue(pixel)<20);
        }
        cropped.recycle();
        assertArrayEquals(raw,Files.readAllBytes(file.toPath()));
        assertEquals(stamp,file.lastModified());
        assertArrayEquals(new byte[]{31,32,33},Files.readAllBytes(xmp));
        assertEquals(0,f.scalar("SELECT count(*) FROM sidecar_jobs"));
    }

    @Test public void invalidOrEmptySelectionsNeverSendFullImage() {
        for (var bad:new RectF[]{new RectF(-.1f,0,.5f,1),new RectF(0,0,1.01f,1),
                new RectF(Float.NaN,0,1,1),new RectF(1,0,1,1),new RectF(0,.8f,1,.3f)})
            assertThrows(IOException.class,()->OnlineSearchImage.prepare(f.context,source,bad));
    }

    @Test public void highEntropyAndTransparentImagesStayBoundedAndOpaque() throws Exception {
        Bitmap b=Bitmap.createBitmap(1680,1680,Bitmap.Config.ARGB_8888);
        var random=new Random(883);
        int[] noise=new int[1680];
        for (int y=0;y<1680;y++) {
            for (int x=0;x<1680;x++) noise[x]=random.nextInt()|0xff000000;
            b.setPixels(noise,0,1680,0,y,1680,1);
        }
        var jpeg=OnlineSearchImage.encode(b);
        b.recycle();
        assertTrue(jpeg.jpeg().length<=2_000_000 && jpeg.width()<=1600 && jpeg.height()==jpeg.width());
        Bitmap transparent=Bitmap.createBitmap(52,3280,Bitmap.Config.ARGB_8888);
        var white=OnlineSearchImage.encode(transparent);
        transparent.recycle();
        assertEquals(1600,white.height());
        Bitmap decoded=OnlineImageSearch.thumbnail(white,96);
        assertTrue(Color.red(decoded.getPixel(0,0))>245 && !decoded.hasAlpha());
        decoded.recycle();
    }

    @Test public void noHiddenOfflineExcludedTrashVideoOrStaleRowsEvenAfterSelection() throws Exception {
        source.requireLive(f.context);
        for(String field:new String[]{"hidden","offline","excluded","deleted","is_video"}) {
            f.db.getWritableDatabase().execSQL("UPDATE media SET "+field+"=1 WHERE id="+item.id);
            assertThrows(IOException.class,()->source.requireLive(f.context));
            f.db.getWritableDatabase().execSQL("UPDATE media SET "+field+"=0 WHERE id="+item.id);
        }
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified+1");
        assertThrows(IOException.class,()->source.requireLive(f.context));
        f.db.getWritableDatabase().execSQL("UPDATE media SET date_modified=date_modified-1");
        source.requireLive(f.context);
        assertThrows(IOException.class,()->OnlineSearchImage.Source.media(f.db.fileEpoch()+1,item).requireLive(f.context));
        assertTrue(file.delete());
        assertThrows(IOException.class,()->source.requireLive(f.context));
    }

    @Test public void pendingHideOrReplacementBeforeBrowserOpenRevokesAccess() throws Exception {
        ticket=SearchHandoff.issue(f.context,browser,source,copy(),false);
        f.db.getWritableDatabase().execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                +"hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?, 'a','b','c','d','e','f','primary',1,0,'g')",new Object[]{item.id});
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket,browser.uid()));
        f.db.getWritableDatabase().execSQL("DELETE FROM hidden_records");
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket,browser.uid()));
    }

    @Test public void aLostContentGrantStopsEvenAnAlreadyPreparedHandoff() throws Exception {
        var image=copy();
        Uri uri=Uri.parse("content://lab383.images/1");
        var provider=new OnlineDocumentFixture(f.context,uri,file);
        var content=document(uri);
        content.requireTransferable(f.context);
        ticket=SearchHandoff.issue(f.context,browser,content,image,false);
        provider.available=false;
        assertThrows(IOException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        provider.available=true;
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
    }

    @Test public void changedDocumentIsBlockedAtPreparationSubmissionAndFinalRead() throws Exception {
        Uri uri=Uri.parse("content://lab384.photos/tree/primary%3APictures/document/primary%3APictures%2Fa.jpg");
        var provider=new OnlineDocumentFixture(f.context,uri,file);
        var document=document(uri);
        assertTrue(document.requireTransferable(f.context));
        provider.modified+=10;
        assertThrows(IOException.class,()->OnlineSearchImage.prepare(f.context,document,null));
        assertEquals("Reject the replacement before decoding",1,provider.opens);
        provider.modified-=10;
        var prepared=OnlineSearchImage.prepare(f.context,document,null);
        assertTrue(prepared.verified());
        provider.bytes++;
        assertThrows(IOException.class,()->document.requireTransferable(f.context));
        provider.bytes--;
        ticket=SearchHandoff.issue(f.context,browser,document,prepared,true);
        provider.modified+=1000;
        assertThrows(IOException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        provider.modified-=1000;
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
    }

    @Test public void incompleteProofDisallowsDirectReadButNotTheApprovedJpeg() throws Exception {
        Uri uri=Uri.parse("content://lab384.photos/document/primary%3APictures%2Fa.jpg");
        var provider=new OnlineDocumentFixture(f.context,uri,file);
        var document=document(uri);
        var checked=OnlineSearchImage.prepare(f.context,document,null);
        ticket=SearchHandoff.issue(f.context,browser,document,checked,true);
        provider.partial=true;
        assertFalse(document.requireTransferable(f.context));
        assertThrows(IOException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        var manual=OnlineSearchImage.prepare(f.context,document,null);
        assertFalse(manual.verified());
        assertThrows(IllegalArgumentException.class,()->SearchHandoff.issue(f.context,browser,document,manual,true));
        ticket=SearchHandoff.issue(f.context,browser,document,manual,false);
        assertArrayEquals(manual.jpeg(),SearchHandoff.take(f.context,ticket,browser.uid()).jpeg());
        provider.unsupported=true;
        assertFalse(document.requireTransferable(f.context));
        provider.available=false;
        assertThrows(IOException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
    }

    @Test public void mediaStoreUsesSecondsAndRejectsTrashPendingOrHiddenLocations() throws Exception {
        Uri uri=Uri.parse("content://media/external_primary/images/media/34");
        var provider=new OnlineDocumentFixture(f.context,uri,file);
        var document=document(uri);
        assertTrue(document.requireTransferable(f.context));
        provider.modified+=2000;
        assertThrows(IOException.class,()->document.requireTransferable(f.context));
        provider.modified-=2000;
        provider.pending=true;
        assertThrows(IOException.class,()->document.requireTransferable(f.context));
        provider.pending=false;provider.trashed=true;
        assertThrows(IOException.class,()->document.requireTransferable(f.context));
        provider.trashed=false;provider.directory="Pictures/.AnimeShelfHidden/private/";
        assertThrows(IOException.class,()->document.requireTransferable(f.context));
    }

    private OnlineSearchImage.Source document(Uri uri) {
        f.db.getWritableDatabase().execSQL("UPDATE media SET uri=? WHERE id=?",new Object[]{uri.toString(),item.id});
        return OnlineSearchImage.Source.media(f.db.fileEpoch(),f.db.getMedia(item.id));
    }

    @Test public void sharedImageMustBeImportedAndCannotAliasPrivateContent() throws Exception {
        var dir=new File(f.context.getCacheDir(),"image-search-share");
        assertTrue(dir.isDirectory()||dir.mkdirs());
        File target=File.createTempFile("query-",".img",dir);
        Files.copy(file.toPath(),target.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Uri shared=Uri.parse("content://example.photos/7");
        Uri saved=Uri.parse(target.toURI().toASCIIString());
        long epoch=f.db.fileEpoch();
        new OnlineSearchImage.Source(epoch,0,saved,shared,0,0).requireLive(f.context);
        for(Uri bad:new Uri[]{Uri.parse("content://"+f.context.getPackageName()+".share/media/2/1"),
                Uri.parse("content://example.photos/.AnimeShelfHidden/7"),
                Uri.parse("content://example.photos/document/primary%3A.AnimeShelfHidden%2F7"),Uri.parse("file:///a.jpg")}) {
            assertThrows(IOException.class,()->new OnlineSearchImage.Source(epoch,0,saved,bad,0,0).requireLive(f.context));
        }
        assertThrows(IOException.class,()->new OnlineSearchImage.Source(epoch,0,Uri.parse(item.uri),shared,0,0).requireLive(f.context));
        f.db.getWritableDatabase().execSQL("UPDATE media SET hidden=1,uri=?",new Object[]{shared.toString()});
        assertThrows(IOException.class,()->new OnlineSearchImage.Source(epoch,0,saved,shared,0,0).requireLive(f.context));
    }

    @Test public void oneBrowserNavigationMayOpenTwiceWithoutExposingOriginal() throws Exception {
        var copy=copy();
        ticket=SearchHandoff.issue(f.context,browser,source,copy,false);
        Intent request=browser.intent(ticket);
        assertEquals(Intent.ACTION_VIEW,request.getAction());
        assertEquals(browser.name(),request.getPackage());
        assertEquals("text/html",request.getType());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,request.getFlags());
        assertNull(request.getExtras());
        assertEquals("content",ticket.getScheme());
        assertFalse(ticket.toString().contains(item.name));
        assertNull(SearchHandoff.describe(ticket,10,null));
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket,10));
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket.buildUpon().fragment("x").build(),browser.uid()));
        long length;
        try(var cursor=SearchHandoff.describe(ticket,browser.uid(),new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE})) {
            assertTrue(cursor.moveToFirst());
            assertEquals("search.html",cursor.getString(0));
            length=cursor.getLong(1);
        }
        // Windows cannot unlink an open file. Exercise the grant and encoder here,
        // and the Android descriptor in the browser smoke test.
        try(var out=new ByteArrayOutputStream()) {
            SearchHandoff.take(f.context,ticket,browser.uid()).writeTo(out);
            assertEquals(length,out.size());
            String page=out.toString(StandardCharsets.UTF_8.name());
            assertTrue(page.contains("action=\"https://saucenao.com/search.php\""));
            assertTrue(page.contains("multipart/form-data"));
            assertFalse(page.contains(item.name)||page.contains(item.path)||page.contains("private-artist"));
            assertFalse(page.contains("DEADLINE")||page.contains("EXPIRY")||page.contains("http://"));
            String data=page.split("atob\\('")[1].split("'\\)")[0];
            assertArrayEquals(copy.jpeg(),Base64.getDecoder().decode(data));
            assertTrue(page.contains("no-referrer") && page.contains("window.stop()"));
            assertTrue(page.contains("nav.type!=='navigate'") && page.contains("history.state"));
            assertEquals(page.indexOf("form.submit()"),page.lastIndexOf("form.submit()"));
            assertTrue(page.contains("form.submit()"));
            assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,10));
            var second=new ByteArrayOutputStream();
            SearchHandoff.take(f.context,ticket,browser.uid()).writeTo(second);
            assertArrayEquals(out.toByteArray(),second.toByteArray());
        }
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        assertFalse(Arrays.stream(f.context.getCacheDir().list()).anyMatch(s->s.startsWith("search-") && s.endsWith(".tmp")));
    }

    @Test public void iqdbPostHasOnlyItsOwnServiceParametersAndBrowser() throws Exception {
        var image=copy();
        var web=new SearchHandoff.Target(OnlineSearchSite.IQDB,browser.name(),browser.uid());
        ticket=SearchHandoff.issue(f.context,web,source,image,false);
        assertEquals("text/html",SearchHandoff.type(ticket));
        var intent=web.intent(ticket);
        assertEquals(Intent.ACTION_VIEW,intent.getAction());
        assertEquals(web.name(),intent.getPackage());
        try(var out=new ByteArrayOutputStream()){
            SearchHandoff.take(f.context,ticket,web.uid()).writeTo(out);
            String page=out.toString(StandardCharsets.UTF_8.name());
            assertTrue(page.contains("action=\"https://iqdb.org/\""));
            assertTrue(page.contains("form-action https://iqdb.org/"));
            assertTrue(page.contains("MAX_FILE_SIZE"));
            assertEquals(8,page.split("name=\"service\\[\\]\"").length-1);
            assertFalse(page.contains("saucenao.com")||page.contains("SITE_")||page.contains(item.path));
            assertFalse(page.contains("name=db") || page.contains("name=hide"));
            String data=page.split("atob\\('")[1].split("'\\)")[0];
            assertArrayEquals(image.jpeg(),Base64.getDecoder().decode(data));
        }
    }

    @Test public void sauceHandoffDoesNotSendAfterLeaving() throws Exception {
        verifyPageEvents(OnlineSearchSite.SAUCE);
    }

    @Test public void iqdbHandoffDoesNotSendAfterLeaving() throws Exception {
        verifyPageEvents(OnlineSearchSite.IQDB);
    }

    private void verifyPageEvents(OnlineSearchSite site) throws Exception {
        var target=new SearchHandoff.Target(site,browser.name(),browser.uid());
        ticket=SearchHandoff.issue(f.context,target,source,copy(),false);
        var html=new ByteArrayOutputStream();
        SearchHandoff.take(f.context,ticket,target.uid()).writeTo(html);
        Process process;
        try {
            process=new ProcessBuilder("node","-").redirectErrorStream(true).start();
        } catch (IOException missingNode) {
            org.junit.Assume.assumeNoException("Install Node.js to execute the browser event harness",missingNode);
            return;
        }
        try {
            try(var input=process.getOutputStream();var harness=getClass().getResourceAsStream("/online-handoff.cjs")) {
                assertNotNull(harness);
                input.write(("const html=Buffer.from('"+Base64.getEncoder().encodeToString(html.toByteArray())
                        +"','base64').toString();\n").getBytes(StandardCharsets.UTF_8));
                harness.transferTo(input);
            }
            assertTrue(process.waitFor(15,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8),0,process.exitValue());
        } finally {process.destroyForcibly();}
    }

    @Test public void lensSharesOnlyAReadOnlyJpegWithTheExplicitRecipient() throws Exception {
        var copy=copy();
        var lens=new SearchHandoff.Target(OnlineSearchSite.LENS,"com.google.android.googlequicksearchbox",1720);
        ticket=SearchHandoff.issue(f.context,lens,source,copy,true);
        var intent=lens.intent(ticket);
        assertEquals("image/jpeg",SearchHandoff.type(ticket));
        assertEquals(Intent.ACTION_SEND,intent.getAction());
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.getFlags());
        assertEquals(lens.name(),intent.getComponent().getPackageName());
        assertEquals("com.google.android.apps.search.lens.LensShareEntryPointActivity",intent.getComponent().getClassName());
        assertEquals(ticket,intent.getParcelableExtra(Intent.EXTRA_STREAM,Uri.class));
        assertEquals(ticket,intent.getClipData().getItemAt(0).getUri());
        assertFalse(ticket.toString().contains(item.name));
        assertNull(SearchHandoff.describe(ticket,9,null));
        try(var cursor=SearchHandoff.describe(ticket,lens.uid(),null)){
            assertTrue(cursor.moveToFirst());
            assertEquals("query.jpg",cursor.getString(0));
            assertEquals(copy.jpeg().length,cursor.getLong(1));
        }
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        try(var out=new ByteArrayOutputStream()){
            SearchHandoff.take(f.context,ticket,lens.uid()).writeTo(out);
            assertArrayEquals(copy.jpeg(),out.toByteArray());
        }
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,lens.uid()));
    }

    @Test public void reopenIsBriefRechecksVisibilityAndStopsOnReturn() throws Exception {
        var image=copy();
        ticket=SearchHandoff.issue(f.context,browser,source,image,false);
        SearchHandoff.take(f.context,ticket,browser.uid());
        ShadowSystemClock.advanceBy(Duration.ofMillis(SearchHandoff.REOPEN_WINDOW+1));
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        SearchHandoff.revoke(f.context,ticket);
        ticket=SearchHandoff.issue(f.context,browser,source,image,false);
        SearchHandoff.take(f.context,ticket,browser.uid());
        SearchHandoff.revoke(f.context,ticket);
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        ticket=SearchHandoff.issue(f.context,browser,source,image,false);
        SearchHandoff.take(f.context,ticket,browser.uid());
        f.db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id="+item.id);
        assertThrows(IOException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
        f.db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id="+item.id);
        assertThrows(FileNotFoundException.class,()->SearchHandoff.take(f.context,ticket,browser.uid()));
    }

    @Test public void cancellationExpiryAndConcurrentHandoffAreFailClosed() throws Exception {
        var image=copy();
        ticket=SearchHandoff.issue(f.context,browser,source,image,false);
        assertThrows(IllegalStateException.class,()->SearchHandoff.issue(f.context,browser,source,image,false));
        SearchHandoff.revoke(f.context,ticket);
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket,browser.uid()));
        ticket=SearchHandoff.issue(f.context,browser,source,image,false);
        ShadowSystemClock.advanceBy(Duration.ofMillis(SearchHandoff.TTL+1));
        assertThrows(FileNotFoundException.class,()->SearchHandoff.open(f.context,ticket,browser.uid()));
    }
}
