package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.SystemClock;
import com.animeshelf.app.security.AppLockManager;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** One user-authorized pipe between two specific local installations. No file paths in the grant. */
final class LibraryHandoff {
    static final String TARGET = "com.animeshelf.app";
    static final String SOURCE = TARGET + ".imagesearch";
    static final String AUTHORITY = SOURCE + ".transfer";
    static final String ACTION = TARGET + ".MIGRATE_LIBRARY";
    static final int REQUEST = 3109;
    static final String PREFS = "library_handoff";
    static final AtomicBoolean RECEIVING = new AtomicBoolean();
    private static final String RELEASE_CERT = "0f05fb83956e50e1f9709abcfe35d70fe931c31a3c1415c9e88d97162dd33a2d";
    private static final String LEGACY_CERT = "1c9e8e252b4b2a2744b795170e3c275a3f15ecdcc9c41fe0f41040bbff9058f3";
    private static final long TIMEOUT = 10 * 60_000L;
    private static Uri offer;
    private static long expires;

    static boolean isSource() { return SOURCE.equals(BuildConfig.APPLICATION_ID); }
    static boolean isTarget() { return TARGET.equals(BuildConfig.APPLICATION_ID); }

    static boolean signed(Context context, String pkg) {
        if (!TARGET.equals(pkg) && !SOURCE.equals(pkg)) return false;
        String hex = TARGET.equals(pkg) ? RELEASE_CERT : LEGACY_CERT;
        byte[] digest = new byte[32];
        for (int i = 0; i < digest.length; i++)
            digest[i] = (byte) Integer.parseInt(hex.substring(2*i, 2*i+2),16);
        try {
            return context.getPackageManager().hasSigningCertificate(pkg,digest,PackageManager.CERT_INPUT_SHA256);
        } catch (SecurityException | UnsupportedOperationException unavailable) {
            return false;
        }
    }

    static boolean checkPair(Context c) {
        return signed(c, SOURCE) && signed(c, TARGET);
    }

    static boolean routeFirstLaunch(Activity activity) {
        if (!isTarget()) return false;
        boolean interrupted = HandoffStore.pending(activity);
        if (!interrupted && !RECEIVING.get() && (AppDatabase.hasExistingDatabaseFile(activity)
                || activity.getSharedPreferences(PREFS,0).getBoolean("startEmpty",false)
                || !checkPair(activity))) return false;
        activity.startActivity(new Intent(activity,HandoffActivity.class));
        activity.finish();
        return true;
    }

    static boolean holdMaintenance(Context c) {
        if (isSource()) return true;
        return isTarget() && (RECEIVING.get() || HandoffStore.pending(c)
                || !AppDatabase.hasExistingDatabaseFile(c));
    }

    static void offer(Activity activity) {
        if (!isSource() || !checkPair(activity)) {
            Ui.toast(activity, "请安装配套的正式版，保留当前应用。签名不匹配时请勿卸载旧版");
            return;
        }
        Ui.confirm(activity,"迁往正式版",
                "将通过本机私有通道复制图库、标签、相册、堆叠、历史任务、回收站、模型与设置。原图和 XMP 留在原处。\n\n"
                + "请先结束批量任务。正式版需要重新授权。保险箱和其密码不迁移。核对完成前请保留旧应用及所有文件，勿在两边同时整理。", () -> {
            if (AppLockManager.needsUnlock(activity) || !checkPair(activity)) {
                Ui.toast(activity,"请先解锁并确认配套版本已安装");
                return;
            }
            revoke(activity);
            Uri uri = issue();
            Intent launch = new Intent(ACTION).setData(uri)
                    .setClassName(TARGET, TARGET + ".ReceiveLibraryActivity")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                activity.startActivityForResult(launch,REQUEST);
            } catch (RuntimeException refused) {
                revoke(activity);
                Ui.toast(activity,"正式版未接受迁移，请检查两个安装包");
            }
        });
    }

    static Uri transferUri(String token) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .appendPath("transfer").appendPath(token).build();
    }

    static boolean valid(Uri uri) {
        if (uri == null) return false;
        String key = uri.getLastPathSegment();
        return key != null && key.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
                && uri.equals(transferUri(key));
    }

    static boolean trustedRequest(Activity a) {
        Intent request = a.getIntent();
        if (!isTarget() || !SOURCE.equals(a.getCallingPackage()) || !ACTION.equals(request.getAction())
                || !valid(request.getData()) || !checkPair(a)) return false;
        var provider = a.getPackageManager().resolveContentProvider(AUTHORITY,0);
        return provider != null && SOURCE.equals(provider.packageName) && !provider.exported;
    }

    static synchronized Uri issue() {
        expires = SystemClock.elapsedRealtime() + TIMEOUT;
        return offer = transferUri(UUID.randomUUID().toString());
    }

    static synchronized boolean consume(Uri uri) {
        if (!valid(uri) || !uri.equals(offer) || SystemClock.elapsedRealtime() >= expires) return false;
        expires = 0;
        return true;
    }

    static synchronized void revoke(Context c) {
        if (offer != null) c.revokeUriPermission(offer,Intent.FLAG_GRANT_READ_URI_PERMISSION);
        offer = null;
        expires = 0;
    }

    private LibraryHandoff() {}
}
