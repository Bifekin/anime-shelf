package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.imagesearch.ImageSearchPixels;
import java.io.IOException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Explicit, single-picture action shared by the local query card and the full-screen viewer. */
public final class OnlineImageSearch {
    public static final String LABEL="网络搜图 ↗";
    private static final String KEY="defaultSite";
    private static final String HELP="浏览器会把去除位置、文件名和其他元数据的 JPEG 副本发送到 SauceNAO。"
            +"最长边 1600 像素，透明处用白底。网站可能暂存副本。返回或停止等待不能撤回已发送的内容。"
            +"\n\n长按「网络搜图」或从大图更多菜单的「网络搜图设置」恢复每次询问。";
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(0,1,2,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final Activity activity;
    private final OnlineSearchImage.Source source;
    private final RectF crop;
    private final BooleanSupplier current;
    private final boolean quick;
    private final SearchStyle style;
    private AlertDialog dialog;
    private ImageView thumb;
    private TextView status;
    private CheckBox remember;
    private Button send;
    private ProgressBar progress;
    private Future<?> work;
    private OnlineSearchImage.Copy copy;
    private SearchHandoff.Browser browser;
    private Uri handoff;
    private boolean sending,closed;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("onlineImageSearch",Context.MODE_PRIVATE);
    }

    public static boolean direct(Context c) {
        return SearchHandoff.SITE.equals(prefs(c).getString(KEY,""));
    }

    public static boolean eligible(Models.MediaItem m) {
        return m!=null && m.id>0 && !m.video && !m.offline && !m.hidden && m.trashedAt<=0;
    }

    public static OnlineImageSearch start(Activity a,Models.MediaItem item,long epoch,Uri local,Uri sharedFrom,
            RectF crop,boolean choose,BooleanSupplier current) {
        if (item==null ? local==null || sharedFrom==null : !eligible(item)) {
            Ui.toast(a,"仅支持可访问的普通静态图片");
            return null;
        }
        var source=item!=null?OnlineSearchImage.Source.media(epoch,item)
                :new OnlineSearchImage.Source(epoch,0,local,sharedFrom,0,0);
        var request=new OnlineImageSearch(a,source,crop,!choose && item!=null && direct(a),current);
        request.show();
        return request;
    }

    private OnlineImageSearch(Activity a,OnlineSearchImage.Source source,RectF region,boolean quick,BooleanSupplier current) {
        this.activity=a;
        this.source=source;
        this.crop=region==null?null:new RectF(region);
        this.quick=quick;
        this.current=current;
        style=new SearchStyle(a);
    }

    private void show() {
        var root=TagUi.column(activity);
        int pad=style.dp(16);
        root.setPadding(pad,style.dp(12),pad,style.dp(12));
        var title=style.row();
        title.addView(style.text("网络搜图",19,style.ink,true));
        title.addView(ContextHelp.tip(activity,"网络搜图",HELP));
        root.addView(title);
        var summary=style.row();
        summary.setPadding(0,style.dp(10),0,style.dp(10));
        thumb=new ImageView(activity);
        thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
        thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        style.surface(thumb,style.tone,5,style.rule);
        if (!quick) {
            var layout=new LinearLayout.LayoutParams(style.dp(64),style.dp(64));
            layout.setMarginEnd(style.dp(12));
            summary.addView(thumb,layout);
        }
        var info=TagUi.column(activity);
        info.addView(style.text(crop!=null?"仅框选区域":source.id()==0?"分享的图片":"当前图片",15,style.ink,true));
        status=style.text(quick?"准备交给浏览器…":"正在生成副本…",13,style.muted,false);
        status.setPadding(0,style.dp(5),0,0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(status);
        summary.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(summary);
        progress=new ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        root.addView(progress,new LinearLayout.LayoutParams(-1,style.dp(4)));
        var warning=style.text(quick?"浏览器将向第三方网站 SauceNAO 发送副本。"
                :"点选后，浏览器会向第三方发送副本。",13,style.ink,false);
        warning.setPadding(0,style.dp(4),0,style.dp(10));
        root.addView(warning);
        if (!quick) {
            var sites=new SearchWrap(activity);
            send=style.action(sites,SearchHandoff.SITE+" ↗",this::submit);
            ActionStyle.primary(send);
            send.setContentDescription("向 SauceNAO 发送副本，查找插画来源");
            send.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            send.setEnabled(false);
            root.addView(sites);
            if (source.id()>0) {
                remember=new CheckBox(activity);
                remember.setText(R.string.online_search_remember);
                ActionStyle.toggle(remember);
                remember.setChecked(direct(activity));
                remember.setOnCheckedChangeListener((v,value)->{
                    if (!value) prefs(activity).edit().remove(KEY).apply();
                });
                var param=new LinearLayout.LayoutParams(-2,-2);
                param.topMargin=style.dp(6);
                root.addView(remember,param);
            }
        }
        var bottom=new SearchWrap(activity,Gravity.END);
        bottom.setPadding(0,style.dp(5),0,0);
        style.footerAction(bottom,"取消",false,this::cancel);
        root.addView(bottom);
        var scroll=new ScrollView(activity);
        scroll.addView(root);
        dialog=new GalleryDialogBuilder(activity).setView(scroll).create();
        dialog.setOnDismissListener(d->release());
        dialog.show();
        style.centeredPanel(dialog);
        dialog.getWindow().setLayout(Math.min(style.dp(420),activity.getResources().getDisplayMetrics().widthPixels),-2);
        work=WORK.submit(this::prepare);
    }

    private void prepare() {
        try {
            var prepared=OnlineSearchImage.prepare(activity,source,crop);
            var target=SearchHandoff.browser(activity);
            OnlineSearchImage.checkCancelled();
            Bitmap image=quick?null:thumbnail(prepared,style.dp(80));
            activity.runOnUiThread(()->{
                if (!valid()) { if(image!=null)image.recycle(); return; }
                copy=prepared;
                browser=target;
                if (quick) { submit(); return; }
                thumb.setImageBitmap(image);
                status.setText(activity.getString(R.string.online_search_copy,copy.width(),copy.height(),(copy.jpeg().length+999)/1000));
                progress.setVisibility(View.GONE);
                send.setEnabled(true);
            });
        } catch (ImageSearchPixels.Animated e) {
            error("网络搜图仅支持静态图片");
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            error(SearchHandoff.NO_BROWSER.equals(e.getMessage())?SearchHandoff.NO_BROWSER:
                    OnlineSearchImage.UNAVAILABLE.equals(e.getMessage())?OnlineSearchImage.UNAVAILABLE:"无法生成搜图副本，未发送图片");
        }
    }

    static Bitmap thumbnail(OnlineSearchImage.Copy copy,int edge) {
        var options=new BitmapFactory.Options();
        options.inSampleSize=1;
        while(Math.max(copy.width(),copy.height())/options.inSampleSize>2*edge) options.inSampleSize*=2;
        return BitmapFactory.decodeByteArray(copy.jpeg(),0,copy.jpeg().length,options);
    }

    private void submit() {
        if (sending || !valid() || copy==null) return;
        sending=true;
        if (send!=null) send.setEnabled(false);
        if (remember!=null) remember.setEnabled(false);
        status.setText(R.string.online_search_recheck);
        progress.setVisibility(View.VISIBLE);
        work=WORK.submit(()->{
            try {
                source.requireTransferable(activity);
                activity.runOnUiThread(this::launch);
            } catch (IOException | RuntimeException e) {
                error(OnlineSearchImage.UNAVAILABLE);
            }
        });
    }

    private void launch() {
        if (!valid()) return;
        try {
            handoff=SearchHandoff.issue(activity,browser,source,copy);
            activity.startActivity(SearchHandoff.view(handoff,browser));
            if (remember!=null && remember.isChecked()) prefs(activity).edit().putString(KEY,SearchHandoff.SITE).apply();
            cancel();
        } catch (RuntimeException failure) {
            close();
            Ui.toast(activity,"无法交给浏览器，请检查默认浏览器或稍后重试");
        }
    }

    private boolean valid() {
        if (closed || !dialog.isShowing()) return false;
        if (!activity.isFinishing() && !activity.isDestroyed() && current.getAsBoolean()) return true;
        cancel();
        return false;
    }

    private void error(String message) {
        activity.runOnUiThread(()->{
            if (valid()) {cancel();Ui.toast(activity,message);}
        });
    }

    private void release() {
        if (closed) return;
        closed=true;
        if (work!=null) work.cancel(true);
        thumb.setImageDrawable(null);
        copy=null;
    }

    public void cancel() {
        release();
        if (dialog.isShowing()) dialog.dismiss();
    }

    public void close() {
        cancel();
        if (handoff!=null) {
            SearchHandoff.revoke(activity,handoff);
            handoff=null;
        }
    }
}
