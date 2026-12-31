package com.animeshelf.app;

import android.content.ClipData;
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

/** A user-initiated form POST or an explicit Lens share. No server, public URL or generic chooser. */
final class SearchHandoff {
    private static final String GOOGLE="com.google.android.googlequicksearchbox";
    private static final String LENS_ENTRY="com.google.android.apps.search.lens.LensShareEntryPointActivity";
    static final long TTL=60_000, REOPEN_WINDOW=8_000;
    static final String NO_BROWSER="无法使用当前默认浏览器。请将 Chrome 等支持本地网页的浏览器设为默认。";
    static final String NO_LENS="未找到兼容的 Google Lens。请检查 Google 应用，或重新选择搜图服务。";
    private static final AtomicReference<Ticket> ACTIVE=new AtomicReference<>();

    record Target(OnlineSearchSite site,String name,int uid) {
        Intent intent(Uri uri) {
            if (site==OnlineSearchSite.LENS) {
                Intent share=new Intent(Intent.ACTION_SEND).setType("image/jpeg")
                        .setClassName(GOOGLE,LENS_ENTRY).putExtra(Intent.EXTRA_STREAM,uri);
                share.setClipData(ClipData.newRawUri("image",uri));
                return share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            return new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"text/html")
                    .setPackage(name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
    }

    record Ticket(Uri uri,int uid,long expires,OnlineSearchImage.Source source,byte[] jpeg,byte[] head,
                  byte[] tail,boolean automatic,boolean lastRead) {
        long length() {
            return head==null?jpeg.length:head.length+4L*((jpeg.length+2)/3)+tail.length;
        }

        void writeTo(OutputStream out) throws IOException {
            if (head!=null) {
                out.write(head);
                try (var encoded=new Base64OutputStream(out,Base64.NO_WRAP|Base64.NO_CLOSE)) {
                    encoded.write(jpeg);
                }
                out.write(tail);
            } else out.write(jpeg);
            if (expires<=SystemClock.elapsedRealtime()) throw new IOException("副本已过期");
        }
    }

    // Restrict discovery and delivery to the tested Google entry. Never fall back to sharing
    // with another app or passing an external target supplied in a preference or intent.
    static Target lens(Context c) {
        Intent share=new Intent(Intent.ACTION_SEND).setType("image/jpeg").setPackage(GOOGLE);
        try {
            for (ResolveInfo match:c.getPackageManager().queryIntentActivities(share,0)) {
                var info=match.activityInfo;
                if (info!=null && info.exported && info.enabled && info.applicationInfo!=null && info.applicationInfo.enabled
                        && GOOGLE.equals(info.packageName) && LENS_ENTRY.equals(info.name))
                    return new Target(OnlineSearchSite.LENS,GOOGLE,info.applicationInfo.uid);
            }
        } catch (RuntimeException unavailable) { /* Optional app absent or inaccessible. */ }
        return null;
    }

    static boolean webAvailable(Context c) {
        try { resolve(c,OnlineSearchSite.SAUCE); return true; }
        catch (IOException | RuntimeException unavailable) { return false; }
    }

    static Target resolve(Context c,OnlineSearchSite site) throws IOException {
        if (site==OnlineSearchSite.LENS) {
            var target=lens(c);
            if (target==null) throw new IOException(NO_LENS);
            return target;
        }
        PackageManager pm=c.getPackageManager();
        Intent web=new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo app=pm.resolveActivity(web,PackageManager.MATCH_DEFAULT_ONLY);
        // This is a package lookup, not a network request. Exclude site-specific app links.
        if (app==null || app.activityInfo==null || "android".equals(app.activityInfo.packageName))
            throw new IOException(NO_BROWSER);
        Target target=new Target(site,app.activityInfo.packageName,app.activityInfo.applicationInfo.uid);
        if (target.intent(uri(c,site)).resolveActivity(pm)==null) throw new IOException(NO_BROWSER);
        return target;
    }

    private static Uri uri(Context c,OnlineSearchSite site) {
        return new Uri.Builder().scheme("content").authority(c.getPackageName()+".share")
                .appendPath("online").appendPath(UUID.randomUUID()+(site==OnlineSearchSite.LENS?".jpg":".html")).build();
    }

    static String type(Uri uri) {
        return uri.getLastPathSegment().endsWith(".jpg")?"image/jpeg":"text/html";
    }

    static Uri issue(Context c,Target target,OnlineSearchImage.Source source,OnlineSearchImage.Copy copy,boolean automatic) {
        if (automatic && (!copy.verified() || source.id()<=0)) throw new IllegalArgumentException("请先确认图片副本");
        OnlineSearchSite site=target.site();
        Uri uri=uri(c,site);
        boolean lens=site==OnlineSearchSite.LENS;
        byte[] head=lens?null:form(site);
        byte[] tail=lens?null:TAIL.replace("EXPIRY",Long.toString(System.currentTimeMillis()+TTL)).getBytes(StandardCharsets.UTF_8);
        Ticket ticket=new Ticket(uri,target.uid(),SystemClock.elapsedRealtime()+TTL,source,copy.jpeg(),head,tail,automatic,lens);
        if (!ACTIVE.compareAndSet(null,ticket)) throw new IllegalStateException("已有搜图副本正在交接");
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
            if (OpenableColumns.DISPLAY_NAME.equals(col)) row.add(t.head==null?"query.jpg":"search.html");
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
            if (!ticket.source.requireTransferable(c) && ticket.automatic) throw new IOException("无法核对文件");
        } catch (IOException | RuntimeException stale) {
            ACTIVE.compareAndSet(ticket,null);
            throw stale;
        }
        long now=SystemClock.elapsedRealtime();
        Ticket next=ticket.lastRead?null:new Ticket(uri,uid,Math.min(ticket.expires,now+REOPEN_WINDOW),
                ticket.source,ticket.jpeg,ticket.head,ticket.tail,ticket.automatic,true);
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

    // Unlink while empty. The receiver gets only a read-only descriptor, even if the app is killed.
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

    // All field names, parameters and destinations are fixed. The selected page contains
    // exactly one site and its own CSP, even when the other sites are available.
    private static byte[] form(OnlineSearchSite site) {
        String fields=switch(site) {
            case SAUCE -> "<input type=hidden name=hide value=3><input type=hidden name=db value=999>";
            case IQDB -> {
                StringBuilder inputs=new StringBuilder("<input type=hidden name=MAX_FILE_SIZE value=8388608>");
                for (int id:new int[]{1,2,3,4,5,6,11,13})
                    inputs.append("<input type=hidden name=\"service[]\" value=").append(id).append('>');
                yield inputs.toString();
            }
            case LENS -> throw new IllegalArgumentException();
        };
        return HEAD.replace("SITE_URL",site.endpoint).replace("SITE_NAME",site.label)
                .replace("SITE_FIELDS",fields).getBytes(StandardCharsets.UTF_8);
    }

    private static final String HEAD="""
            <!doctype html><html lang="zh-CN"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="referrer" content="no-referrer">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action SITE_URL; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
            <title>次元相册 · 网络搜图</title>
            <style>:root{color-scheme:light dark;font:16px system-ui}body{margin:12vh auto;padding:24px;max-width:28em}
            progress{width:100%}button{font:inherit;margin-top:16px;padding:6px 16px}</style>
            <strong>SITE_NAME</strong><p id="status">浏览器无法提交此副本，请返回相册并使用支持本地网页的浏览器。</p>
            <progress hidden></progress><br><button hidden>停止</button>
            <form method="post" enctype="multipart/form-data" action="SITE_URL">
            SITE_FIELDS</form>
            <script>
            (()=>{const msg=document.getElementById('status'), progress=document.querySelector('progress'),
            stop=document.querySelector('button'), form=document.forms[0];
            if(!window.FormDataEvent)return;
            const nav=performance.getEntriesByType('navigation')[0];
            if(!nav || nav.type!=='navigate' || document.wasDiscarded || history.state){
              msg.textContent='此副本已失效，请返回相册重新搜图。';return;
            }
            const decode=()=>atob('""";
    private static final String TAIL="""
            ');
            let used=false,timer;
            function closePage(){
              used=true;
              document.removeEventListener('visibilitychange',send);
              clearTimeout(timer);stop.onclick=null;stop.hidden=progress.hidden=true;
              msg.textContent='此副本已失效，请返回相册重新搜图。';
            }
            function end(reason){closePage();window.stop();msg.textContent=reason+'。请返回相册，已发送的内容无法撤回。';}
            window.addEventListener('pagehide',closePage,{once:true});
            window.addEventListener('pageshow',e=>{if(e.persisted)closePage();});
            function send(){
              if(used || document.visibilityState!=='visible')return;
              if(Date.now()>=EXPIRY){closePage();return;}
              used=true;
              document.removeEventListener('visibilitychange',send);
              history.replaceState({sent:true},'');
              const data=decode(),bytes=new Uint8Array(data.length);
              for(let i=0;i<data.length;i++)bytes[i]=data.charCodeAt(i);
              form.addEventListener('formdata',e=>e.formData.append('file',new Blob([bytes],{type:'image/jpeg'}),'query.jpg'),{once:true});
              msg.textContent='正在发送副本并等待结果…';stop.hidden=progress.hidden=false;
              timer=setTimeout(()=>end('等待超时'),45000);
              stop.onclick=()=>end('已停止等待');
              form.submit();
            }
            document.addEventListener('visibilitychange',send);send();
            })();
            </script></html>
            """;
}
