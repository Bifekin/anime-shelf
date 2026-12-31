package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Base64OutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** A user-initiated browser POST. No listener, remote script, public image URL or second query. */
final class SearchHandoff {
    static final String SITE="SauceNAO";
    static final long TTL=60_000, REOPEN_WINDOW=8_000;
    static final String NO_BROWSER="找不到能打开搜图副本的浏览器。请将 Chrome 等兼容浏览器设为默认。";
    private static final AtomicReference<Ticket> ACTIVE=new AtomicReference<>();

    record Browser(String name,int uid) {}
    record Ticket(Uri uri,int uid,long expires,OnlineSearchImage.Source source,byte[] jpeg,byte[] tail,
                  boolean lastRead) {
        long length() {
            return HEAD.getBytes(StandardCharsets.UTF_8).length + 4L*((jpeg.length+2)/3)
                    + tail.length;
        }

        void writeTo(OutputStream out) throws IOException {
            out.write(HEAD.getBytes(StandardCharsets.UTF_8));
            try (var encoded=new Base64OutputStream(out,Base64.NO_WRAP|Base64.NO_CLOSE)) {
                encoded.write(jpeg);
            }
            long remaining=expires-SystemClock.elapsedRealtime();
            if (remaining<=0) throw new IOException("副本已过期");
            out.write(tail);
        }
    }

    static Intent view(Uri uri,Browser target) {
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"text/html")
                .setPackage(target.name()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static Browser browser(Context c) throws IOException {
        PackageManager pm=c.getPackageManager();
        Intent web=new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo app=pm.resolveActivity(web,PackageManager.MATCH_DEFAULT_ONLY);
        // Resolve a reserved, non-routable web address to exclude site-specific app links.
        // No connection is made. Never hand a query to the system HTML viewer or a chooser.
        if (app==null || app.activityInfo==null || "android".equals(app.activityInfo.packageName))
            throw new IOException(NO_BROWSER);
        Browser target=new Browser(app.activityInfo.packageName,app.activityInfo.applicationInfo.uid);
        if (view(uri(c),target).resolveActivity(pm)==null) throw new IOException(NO_BROWSER);
        return target;
    }

    private static Uri uri(Context c) {
        return new Uri.Builder().scheme("content").authority(c.getPackageName()+".share")
                .appendPath("online").appendPath(UUID.randomUUID()+".html").build();
    }

    static Uri issue(Context c,Browser target,OnlineSearchImage.Source source,OnlineSearchImage.Copy copy) {
        Uri uri=uri(c);
        byte[] tail=TAIL.replace("EXPIRY",Long.toString(System.currentTimeMillis()+TTL)).getBytes(StandardCharsets.UTF_8);
        Ticket ticket=new Ticket(uri,target.uid(),SystemClock.elapsedRealtime()+TTL,source,copy.jpeg(),tail,false);
        if (!ACTIVE.compareAndSet(null,ticket)) throw new IllegalStateException("已有副本正在交给浏览器");
        Context app=c.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(()->revoke(app,uri),TTL);
        return uri;
    }

    static void revoke(Context c,Uri uri) {
        ACTIVE.updateAndGet(t->t!=null && t.uri.equals(uri)?null:t);
        c.revokeUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private static Ticket valid(Uri uri,int uid) {
        Ticket t=ACTIVE.get();
        return t!=null && t.uid==uid && t.uri.equals(uri) && SystemClock.elapsedRealtime()<t.expires ? t:null;
    }

    static Cursor describe(Uri uri,int uid,String[] projection) {
        Ticket t=valid(uri,uid);
        if (t==null) return null;
        String[] columns=projection!=null?projection:new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor result=new MatrixCursor(columns);
        var row=result.newRow();
        for (String col:columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) row.add("search.html");
            else if (OpenableColumns.SIZE.equals(col)) row.add(t.length());
            else row.add(null);
        }
        return result;
    }

    // Chrome opens a content URI twice for a single navigation. Allow one quick reopen
    // by the same browser only. Neither issuing nor revoking waits for provider I/O.
    static synchronized Ticket take(Context c,Uri uri,int uid) throws IOException {
        Ticket ticket=valid(uri,uid);
        if (ticket==null) throw new FileNotFoundException("搜图副本已失效");
        try {
            ticket.source.requireTransferable(c);
        } catch (IOException | RuntimeException stale) {
            ACTIVE.compareAndSet(ticket,null);
            throw stale;
        }
        long now=SystemClock.elapsedRealtime();
        Ticket next=ticket.lastRead?null:new Ticket(uri,uid,Math.min(ticket.expires,now+REOPEN_WINDOW),
                ticket.source,ticket.jpeg,ticket.tail,true);
        if (now>=ticket.expires || !ACTIVE.compareAndSet(ticket,next))
            throw new FileNotFoundException("搜图副本已失效");
        return ticket;
    }

    static ParcelFileDescriptor open(Context c,Uri uri,int uid) throws FileNotFoundException {
        long caller=Binder.clearCallingIdentity();
        try {
            return document(c,take(c,uri,uid));
        } catch (IOException | RuntimeException stale) {
            throw new FileNotFoundException("搜图副本已失效，请返回相册重新选择");
        } finally {
            Binder.restoreCallingIdentity(caller);
        }
    }

    // Unlink while empty. The browser gets only a read-only descriptor, even if the app is killed.
    private static ParcelFileDescriptor document(Context c,Ticket ticket) throws IOException {
        File temp=File.createTempFile("search-",".tmp",c.getCacheDir());
        ParcelFileDescriptor fd=null;
        try {
            try (var out=new FileOutputStream(temp)) {
                fd=ParcelFileDescriptor.open(temp,ParcelFileDescriptor.MODE_READ_ONLY);
                if (!temp.delete()) throw new IOException();
                ticket.writeTo(out);
            }
            return fd;
        } catch (IOException | RuntimeException failure) {
            if (fd!=null) fd.close();
            throw failure;
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    // Only a Base64 JPEG and a numeric deadline vary. The browser submits its own form directly.
    private static final String HEAD="""
            <!doctype html><html lang="zh-CN"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="referrer" content="no-referrer">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action https://saucenao.com/search.php; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
            <title>次元相册 · 网络搜图</title>
            <style>:root{color-scheme:light dark;font:16px system-ui}body{margin:12vh auto;padding:24px;max-width:28em}
            progress{width:100%}button{font:inherit;margin-top:16px;padding:6px 16px}</style>
            <strong>SauceNAO</strong><p id="status">浏览器无法提交此副本，请返回相册并使用支持本地网页的浏览器。</p>
            <progress hidden></progress><br><button hidden>停止</button>
            <form method="post" enctype="multipart/form-data" action="https://saucenao.com/search.php">
            <input type="hidden" name="hide" value="3"><input type="hidden" name="db" value="999"></form>
            <script>
            (()=>{const msg=document.getElementById('status'), progress=document.querySelector('progress'),
            stop=document.querySelector('button'), form=document.forms[0];
            if(!window.FormDataEvent)return;
            const nav=performance.getEntriesByType('navigation')[0];
            if(!nav || nav.type!=='navigate' || document.wasDiscarded || history.state){
              msg.textContent='此副本已失效，请返回相册重新搜图。';return;
            }
            const data=atob('""";
    private static final String TAIL="""
            '), bytes=new Uint8Array(data.length);
            for(let i=0;i<data.length;i++)bytes[i]=data.charCodeAt(i);
            function end(reason){window.stop();stop.hidden=progress.hidden=true;msg.textContent=reason+'。请返回相册，已发送的内容无法撤回。';}
            function send(){
              if(document.visibilityState!=='visible')return;
              document.removeEventListener('visibilitychange',send);
              if(Date.now()>EXPIRY){msg.textContent='副本已失效，请返回相册重新搜图。';return;}
              history.replaceState({sent:true},'');
              form.addEventListener('formdata',e=>e.formData.append('file',new Blob([bytes],{type:'image/jpeg'}),'query.jpg'),{once:true});
              msg.textContent='正在发送副本并等待结果…';stop.hidden=progress.hidden=false;
              let timer=setTimeout(()=>end('等待超时'),45000);
              stop.onclick=()=>{clearTimeout(timer);end('已停止等待');};
              window.addEventListener('pagehide',()=>clearTimeout(timer),{once:true});
              form.submit();
            }
            document.addEventListener('visibilitychange',send);send();
            })();
            </script></html>
            """;
}
