package com.animeshelf.app;

import android.content.Context;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipFile;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class DiagnosticPrivacyTest {
    private static final String FRAME="at com.animeshelf.app.ToolsActivity.showDiagnostics(ToolsActivity.java:96)";
    private static final String OLD="time=20261218-121100-300\nversion=2.0.127 (264)\n"
            +"thread=UnlistedArtist\njava.io.IOException: /storage/emulated/0/Pictures/Copy Secret/Name03.png\n"
            +"  "+FRAME+"\nCaused by: java.lang.IllegalStateException: content://sample/tree/primary%3AAnime%2FNoExport\n"
            +"   at com.animeshelf.app.Reader.read(Reader.java:90)\n"
            +"content://com.animeshelf.app.imagesearch.transfer/transfer/private-token\n"
            +"<storage>/Illustrations/Old Folder/UnlistedArtist.jpg\n"
            +"file:///data/user/0/com.animeshelf.app/files/PersonalAlbum/secret.xmp\n"
            +"tag=BlueName PIN=unused-secret\n";
    static void noPrivateData(String value) {
        for(String text:new String[]{"Copy Secret","Name03","UnlistedArtist","NoExport","PersonalAlbum",
                "secret.xmp","private-token","content://","file:/","Old Folder","BlueName","unused-secret"})
            assertFalse(text,value.contains(text));
    }

    @Test public void summaryAndZipMustNotRetainNamesUrisOrOldPartialRedactions() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        File logs=new File(c.getFilesDir(),"crashes");
        assertTrue(logs.isDirectory() || logs.mkdirs());
        File log=new File(logs,"crash-UnlistedArtist.log");
        Files.write(log.toPath(),OLD.getBytes(StandardCharsets.UTF_8));
        File target=null;
        try {
            target=GalleryApplication.exportDiagnosticBundle(c,
                    "Media: 1200\nPath: /Users/test/Desktop/Name03.png\nfile:///sdcard/secret.xmp\n"+FRAME);
            try(var zip=new ZipFile(target)){
                StringBuilder report=new StringBuilder();
                var entries=zip.entries();
                while(entries.hasMoreElements()){
                    var entry=entries.nextElement();
                    try(var input=zip.getInputStream(entry)){
                        report.append(entry.getName()).append('\n')
                                .append(new String(input.readAllBytes(),StandardCharsets.UTF_8)).append('\n');
                    }
                }
                String contents=report.toString();
                noPrivateData(contents);
                assertTrue(contents.contains("Media: 1200"));
                assertTrue(contents.contains("java.io.IOException"));
                assertTrue(contents.contains("Caused by: java.lang.IllegalStateException"));
                assertTrue(contents.contains("Reader.java:90"));
                assertTrue(contents.contains(FRAME));
            }
        } finally {
            Files.deleteIfExists(log.toPath());
            if(target!=null)Files.deleteIfExists(target.toPath());
        }
    }

    @Test public void exceptionStructureSurvivesButMessagesAndCustomThreadsDoNot() {
        String safe=DiagnosticLogs.filter(OLD+"main_thread_stall_ms=4000\nthread=main\n"
                +"kotlin.OutOfMemoryError: /mnt/media_rw/010F-E912/secret.xmp\n"
                +"  at android.graphics.Bitmap.nativeCreate(Native Method)\n"
                +"  at a.b.d(Unknown Source:17)\n  ... 3 more\n");
        noPrivateData(safe);
        assertTrue(safe.contains("main_thread_stall_ms=4000"));
        assertTrue(safe.contains("thread=worker\n"));
        assertTrue(safe.contains("thread=main\n"));
        assertTrue(safe.contains("kotlin.OutOfMemoryError\n"));
        assertTrue(safe.contains("nativeCreate(Native Method)"));
        assertTrue(safe.contains("Unknown Source:17"));
        assertTrue(safe.contains("... 3 more"));
        assertEquals(safe,DiagnosticLogs.filter(safe));
        String summary="崩溃/ANR 日志：1 份\n标签 / 相册：100 / 4\n"+safe;
        assertEquals(summary,GalleryApplication.sanitizeDiagnosticText(summary));
        for(String path:new String[]{"/storage/emulated/0/Secret Dir/Art.png",
                "/sdcard/Secret Dir/Art.png","<storage>\\Pictures\\Secret Dir\\Art.png",
                "/data/user/0/test/files/Secret Dir/Art.png","C:\\Users\\Secret Dir\\Art.png",
                "file:///sdcard/Secret Dir/Art.png","content://x/tree/Secret%20Dir%2FArt.png",
                "content%3A%2F%2Ftree%2FSecret%2FArt.png","https://host/Secret/Art.png?token=value"}) {
            assertEquals("Path: <storage>\n"+FRAME, GalleryApplication.sanitizeDiagnosticText("Path: "+path+"\n"+FRAME));
        }
    }

    @Test public void staleOversizeAndLinkedLogsCannotExpandTheExport() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        File logs=new File(c.getFilesDir(),"crashes");
        assertTrue(logs.isDirectory() || logs.mkdirs());
        File outside=new File(c.getFilesDir(),"outside.log");
        Files.write(outside.toPath(),"main_thread_stall_ms=7654321".getBytes(StandardCharsets.UTF_8));
        File large=new File(logs,"crash-20261218-121100-300.log");
        Files.write(large.toPath(),(FRAME+"\n"+"A".repeat(DiagnosticLogs.MAX_BYTES)
                +"\nmain_thread_stall_ms=999999\n").getBytes(StandardCharsets.UTF_8));
        assertEquals("crash-20261218-121100-300.log",DiagnosticLogs.label(large,0));
        File link=new File(logs,"anr-20261218-121103-200.log");
        try {
            String read=DiagnosticLogs.read(large);
            assertTrue(read.contains(FRAME));
            assertFalse(read.contains("999999"));
            // The host may not allow symbolic links, for example on Windows without Developer Mode.
            try {
                Files.createSymbolicLink(link.toPath(),outside.toPath());
            } catch (java.nio.file.FileSystemException | UnsupportedOperationException noLinks) {
                assertTrue(link.mkdir());
            }
            assertFalse(java.util.Arrays.asList(DiagnosticLogs.list(c)).contains(link));
            assertTrue(outside.isFile());
        } finally {
            Files.deleteIfExists(link.toPath());
            Files.deleteIfExists(outside.toPath());
            Files.deleteIfExists(large.toPath());
        }
    }

    @Test public void writingRequiresEmptyRegularDestinationAndRefusesFileUris() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        File zip=File.createTempFile("source",".zip",c.getCacheDir());
        File dest=File.createTempFile("target",".zip",c.getCacheDir());
        byte[] content={1,2,3,4};
        Files.write(zip.toPath(),content);
        try {
            assertThrows(java.io.IOException.class,()->DiagnosticLogs.save(c,android.net.Uri.fromFile(dest),zip));
            assertEquals(0,dest.length());
            DiagnosticLogs.writeNew(android.os.ParcelFileDescriptor.open(dest,
                    android.os.ParcelFileDescriptor.MODE_READ_WRITE),zip);
            assertArrayEquals(content,Files.readAllBytes(dest.toPath()));
            Files.write(zip.toPath(),new byte[]{7,8});
            assertThrows(java.io.IOException.class,()->DiagnosticLogs.writeNew(
                    android.os.ParcelFileDescriptor.open(dest,android.os.ParcelFileDescriptor.MODE_READ_WRITE),zip));
            assertArrayEquals(content,Files.readAllBytes(dest.toPath()));
        } finally {
            Files.deleteIfExists(zip.toPath());
            Files.deleteIfExists(dest.toPath());
        }
    }
}
