package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.*;
import com.animeshelf.app.security.AppLockManager;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** First-launch gate. No gallery helper is opened until the handoff is complete. */
public class HandoffActivity extends Activity {
    private final AtomicBoolean stop = new AtomicBoolean();
    private volatile boolean committing;
    private boolean busy;
    private LinearLayout panel;
    private TextView message;
    private long lastProgress;

    protected boolean inbound() { return false; }

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (!LibraryHandoff.isTarget() || (inbound() && !LibraryHandoff.trustedRequest(this))) {
            finish();
            return;
        }
        if (LibraryHandoff.RECEIVING.get()) {
            Ui.toast(this,"正在迁入，请返回进度页面");
            finish();
        } else if (HandoffStore.pending(this)) {
            resumeInstall();
        } else if (AppDatabase.hasExistingDatabaseFile(this)) {
            failure("正式版已有图库，未覆盖任何内容。");
        } else if (inbound()) {
            screen("迁入旧版图库","从本机旧版复制图库和设置，含未保存的标注、私有回收站与已导入模型。"
                    + "不会移动原图或覆盖现有图库。\n\n请留出一份副本的可用空间。完成后需要重新授权媒体和目录。");
            button("开始迁入",true,() -> start(false));
            button("取消",false,this::finish);
        } else {
            screen("从旧版继续","检测到图搜版。请先用配套的旧版迁出包覆盖升级该应用，然后在旧版「设置 → 备份和还原 → 迁往正式版」发起迁移。"
                    + "\n\n请保留旧应用和文件。保险箱和其密码不迁移。");
            button("打开旧版",true,this::openSource);
            button("从空图库开始",false,() -> Ui.confirm(this,"从空图库开始",
                    "新建后不能合并迁入旧库。旧应用和数据将保留。确定单独使用空图库吗？",() -> {
                        if (LibraryHandoff.RECEIVING.get() || HandoffStore.pending(this)) return;
                        getSharedPreferences(LibraryHandoff.PREFS,0).edit().putBoolean("startEmpty",true).apply();
                        openLibrary();
                    }));
        }
    }

    private void openSource() {
        if (LibraryHandoff.checkPair(this)) {
            try {
                startActivity(new Intent().setClassName(LibraryHandoff.SOURCE,LibraryHandoff.TARGET+".MainActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
                return;
            } catch (RuntimeException ignored) {}
        }
        Ui.toast(this,"找不到配套的旧版，请核对安装包");
    }

    private void resumeInstall() {
        screen("继续迁入","已通过完整性校验，上次在启用正式图库前中断。无需重新传输。");
        button("继续完成",true,() -> start(true));
        button("稍后",false,this::finish);
    }

    private void start(boolean resume) {
        if (busy || !LibraryHandoff.RECEIVING.compareAndSet(false,true)) return;
        busy=true;
        stop.set(false);
        committing=resume;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        screen("正在迁入",resume?"正在启用已核验的图库…":"正在准备旧版数据库…");
        panel.addView(new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal));
        ((ProgressBar)panel.getChildAt(panel.getChildCount()-1)).setIndeterminate(true);
        if (!resume) button("停止迁入",false,this::requestStop);
        new Thread(() -> execute(resume),"ReceiveLibrary").start();
    }

    private void execute(boolean resume) {
        try {
            if (!resume) {
                if (!inbound() || !LibraryHandoff.trustedRequest(this)) throw new SecurityException();
                File files=new File(getPackageManager().getApplicationInfo(LibraryHandoff.SOURCE,0).dataDir,"files");
                var uri=getIntent().getData();
                try (ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(uri,"r")) {
                    if (fd==null) throw new IOException();
                    try (var stream=new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                        HandoffStore.prepare(this,stream,files,this::progress);
                    }
                }
            }
            String report=HandoffStore.finish(this);
            runOnUiThread(() -> complete(report));
        } catch (Exception error) {
            // Never display source paths, PIN settings or untrusted provider errors.
            String reason=stop.get()?"已停止，旧库不受影响。":"未迁入。请检查剩余空间、配套版本及旧版未完成的任务，包括隐藏或取消隐藏。"
                    + "正式版有数据时不会覆盖。请从旧版重新发起。";
            runOnUiThread(() -> failure(reason));
        } finally {
            LibraryHandoff.RECEIVING.set(false);
        }
    }

    private void progress(long bytes) throws IOException {
        if (stop.get()) throw new InterruptedIOException();
        if (bytes==-2) committing=true;
        long now=SystemClock.elapsedRealtime();
        if (bytes>=0 && now-lastProgress<200) return;
        lastProgress=now;
        String update=bytes==-2?"正在启用图库…":bytes==-1?"正在核验数据库、回收站和关联…":
                "已接收 "+android.text.format.Formatter.formatFileSize(this,bytes)+"，请保持此页打开";
        runOnUiThread(() -> { if (busy && !isDestroyed()) message.setText(update); });
    }

    private void requestStop() {
        if (committing) Ui.toast(this,"正在启用图库，请稍候");
        else {
            stop.set(true);
            message.setText("正在停止并清理未完成的副本…");
        }
    }

    private void complete(String report) {
        if (isDestroyed()) return;
        busy=false;
        setResult(RESULT_OK);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        screen("已迁入正式版",(AppLockManager.needsUnlock(this)?"请使用原应用锁 PIN 解锁。":report)
                + "\n\n请在「设置 → 备份和还原 → 迁移核对」重新授权原目录。生物识别和保险箱需重新设置。"
                + "\n\n核对前请保留旧应用，后续仅在正式版整理。已启用的回收站自动清理将在核对后恢复。");
        if (!AppLockManager.needsUnlock(this)) {
            if (android.os.Build.VERSION.SDK_INT>=30 && !StorageAccess.allFilesAccess())
                button("授权本机文件",true,() -> FilePermissionUi.explain(this));
            button("选择可访问的照片和视频",false,() -> requestPermissions(MainActivity.neededPermissions(),3120));
        }
        button("打开正式图库",true,this::openLibrary);
    }

    private void failure(String reason) {
        if (isDestroyed()) return;
        busy=false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (HandoffStore.pending(this)) {
            resumeInstall();
            return;
        }
        screen("旧库已保留",reason);
        button("返回",true,this::finish);
    }

    private void openLibrary() {
        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    @Override public void onBackPressed() {
        if (busy) requestStop(); else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (busy && !committing) stop.set(true);
        super.onDestroy();
    }

    private void screen(String title,String body) {
        var page=new ScrollView(this);
        page.setFitsSystemWindows(true);
        page.setBackgroundColor(GalleryTone.of(this).page);
        panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad=Ui.dp(this,22);
        panel.setPadding(pad,2*pad,pad,pad);
        panel.addView(Ui.title(this,title,21));
        message=Ui.muted(this,body);
        message.setTextSize(15);
        message.setLineSpacing(0,1.18f);
        message.setPadding(0,pad,0,pad);
        panel.addView(message);
        int width=Math.min(getResources().getDisplayMetrics().widthPixels,Ui.dp(this,560));
        page.addView(panel,new FrameLayout.LayoutParams(width,-2,Gravity.CENTER_HORIZONTAL));
        setContentView(page);
    }

    private void button(String label,boolean primary,Runnable action) {
        Button button=Ui.button(this,label);
        if (primary) ActionStyle.primary(button);
        button.setOnClickListener(v -> action.run());
        var lp=new LinearLayout.LayoutParams(-2,-2);
        lp.topMargin=Ui.dp(this,10);
        panel.addView(button,lp);
    }
}
