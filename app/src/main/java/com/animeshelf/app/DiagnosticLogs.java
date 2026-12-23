package com.animeshelf.app;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.regex.Pattern;

/** Only diagnostic structure may leave the app. Exception messages can contain arbitrary media text. */
final class DiagnosticLogs {
    static final int LIMIT = 10;
    static final int MAX_BYTES = 256 * 1024;
    private static final Pattern GENERATED =
            Pattern.compile("(?:anr|crash)-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.log");
    private static final Pattern PATH = Pattern.compile(
            "(?i)(?:<storage>|\\b(?:file|content|https?|android\\.resource)(?::|%3a)|"
            +"[a-z]:[/\\\\]|\\\\\\\\|%2f|%5c|/(?:storage|sdcard|mnt|data|Users|home)/"
            +"|(?<![\\p{L}\\p{N}._-])/(?!\\s|$)).*");
    private static final Pattern HEADER = Pattern.compile(
            "(?:time=[0-9]{8}-[0-9]{6}-[0-9]{3}|version=[a-zA-Z0-9._-]{1,65} \\([0-9]+\\)"
            +"|schema=[0-9]+|sdk=[0-9]+|main_thread_stall_ms=[0-9]+|\\.\\.\\. [0-9]+ more)");
    private static final Pattern EXCEPTION = Pattern.compile(
            "((?:Caused by: |Suppressed: )?[\\w.$]+(?:Exception|Error|Throwable))(?::.*)?");
    private static final Pattern FRAME = Pattern.compile(
            "at [\\w.$<>-]+\\((?:Native Method|Unknown Source(?::[0-9]+)?|(?:[\\w$.-]+\\.(?:java|kt|kts)"
            +"|SourceFile)(?::[0-9]+)?)\\)");

    private DiagnosticLogs() {}

    static File[] list(Context context) {
        File dir = new File(context.getFilesDir(), "crashes");
        if (Files.isSymbolicLink(dir.toPath())) return new File[0];
        File[] logs = dir.listFiles(f -> f.getName().endsWith(".log")
                && Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS));
        if (logs == null) return new File[0];
        Arrays.sort(logs, Comparator.comparingLong(File::lastModified).reversed());
        return logs;
    }

    static String label(File file, int index) {
        String name=file.getName();
        return GENERATED.matcher(name).matches() ? name : "history-" + (index + 1) + ".log";
    }

    /** Compact, content-free indicator for settings. Called on a worker with list() results. */
    static String indicator(File[] logs) {
        if(logs.length==0)return "";
        int crashes=0,stalls=0;
        long latestCrash=0,latestStall=0;
        for(File log:logs){
            String name=log.getName();
            if(!GENERATED.matcher(name).matches())continue;
            if(name.startsWith("crash-")){
                crashes++;
                latestCrash=Math.max(latestCrash,log.lastModified());
            }else{
                stalls++;
                latestStall=Math.max(latestStall,log.lastModified());
            }
        }
        if(crashes+stalls==0)return "诊断记录 "+logs.length;
        long latest=crashes>0?latestCrash:latestStall;
        String counts=crashes>0?"崩溃 "+crashes:"卡顿 "+stalls;
        if(latest>0){
            String pattern=android.text.format.DateUtils.isToday(latest)?"HH:mm":"MM/dd HH:mm";
            counts+=" · "+new java.text.SimpleDateFormat(pattern,java.util.Locale.ROOT)
                    .format(new java.util.Date(latest));
        }
        if(crashes>0&&stalls>0)counts+=" · 卡顿 "+stalls;
        return counts;
    }

    // Mask the entire rest of the line, including spaces, filenames and old <storage> paths.
    static String summary(String text) {
        if (text == null || text.isEmpty()) return "";
        return PATH.matcher(text).replaceAll("<storage>");
    }

    static void save(Context context, android.net.Uri uri, File zip) throws IOException {
        if (uri == null || !"content".equals(uri.getScheme())
                || !android.provider.DocumentsContract.isDocumentUri(context,uri)) {
            throw new IOException("Choose a new document");
        }
        // ACTION_CREATE_DOCUMENT should return a new document. Never open a possibly
        // existing destination in a truncating mode and do not follow file: URIs.
        writeNew(context.getContentResolver().openFileDescriptor(uri,"rw"),zip);
    }

    static void writeNew(android.os.ParcelFileDescriptor fd, File zip) throws IOException {
        if (fd==null) throw new IOException("Missing document");
        try (var out=new android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
            if (fd.getStatSize()!=0) throw new IOException("Expected an empty document");
            Files.copy(zip.toPath(),out);
            out.flush();
        }
    }

    static String read(File log) throws IOException {
        byte[] data=new byte[(int)Math.min(MAX_BYTES,log.length())];
        int used=0;
        try (var in=Files.newInputStream(log.toPath(),LinkOption.NOFOLLOW_LINKS)) {
            while (used<data.length) {
                int n=in.read(data,used,data.length-used);
                if (n<0) break;
                used+=n;
            }
        }
        return filter(new String(data,0,used,StandardCharsets.UTF_8));
    }

    static String filter(String text) {
        StringBuilder out=new StringBuilder();
        int end=Math.min(text.length(),MAX_BYTES);
        for(int start=0;start<end;){
            int nl=text.indexOf('\n',start);
            if(nl<0 || nl>end)nl=end;
            String line=text.substring(start,nl).trim();
            start=nl+1;
            if (line.isEmpty()) continue;
            if (line.startsWith("thread=")) {
                out.append("thread=main".equals(line)?"thread=main\n":"thread=worker\n");
                continue;
            }
            if (line.startsWith("sdk=") && line.contains(" ")) line=line.substring(0,line.indexOf(' '));
            if (HEADER.matcher(line).matches()) out.append(line).append('\n');
            else if (line.length()<=1024 && FRAME.matcher(line).matches()) out.append("  ").append(line).append('\n');
            else {
                var error=EXCEPTION.matcher(line);
                if (error.matches()) out.append(error.group(1)).append('\n');
            }
        }
        return out.toString();
    }
}
