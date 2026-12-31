package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.RectF;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.animeshelf.app.imagesearch.ImageSearchPixels;
import java.io.IOException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Single-picture action shared by the query card and viewer. Only an explicit tap may start it. */
public final class OnlineImageSearch {
    public static final String LABEL="网络搜图 ↗";
    private static final String HELP="浏览器将副本直接发给所选网站，Google Lens 使用本机 Google 应用。"
            +"只提供去除文件名、位置和其他元数据的 JPEG，最长边 1600 像素，透明处填白。画面文字仍可见。"
            +"第三方可能暂存图片，已发内容无法撤回。"
            +"\n\n长按「网络搜图」或在「设置 → 以图搜图」更改默认服务。";
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(0,1,2,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final Activity activity;
    private final OnlineSearchImage.Source source;
    private final RectF crop;
    private final BooleanSupplier current;
    private final OnlineSearchPanel panel;
    private final ImageView thumb;
    private final TextView status,warning;
    private final LinearLayout choices;
    private final CheckBox remember;
    private final ProgressBar progress;
    private final Button retry,dismiss;
    private Future<?> work;
    private OnlineSearchImage.Copy copy;
    private Uri handoff;
    private boolean sending,closed;

    public static boolean eligible(Models.MediaItem m) {
        return m!=null && m.id>0 && !m.video && !m.offline && !m.hidden && m.trashedAt<=0;
    }

    public static OnlineImageSearch start(Activity a,Models.MediaItem item,long epoch,Uri local,Uri sharedFrom,
            RectF crop,BooleanSupplier current) {
        if (item==null ? local==null || sharedFrom==null : !eligible(item)) {
            new GalleryDialogBuilder(a).setTitle("网络搜图").setMessage("仅支持可访问的普通静态图片。")
                    .setNegativeButton("关闭",null).show();
            return null;
        }
        var source=item!=null?OnlineSearchImage.Source.media(epoch,item)
                :new OnlineSearchImage.Source(epoch,0,local,sharedFrom,0,0);
        var action=new OnlineImageSearch(a,source,crop,current);
        if (a instanceof BaseGalleryActivity host) host.trackOnlineSearch(action);
        action.panel.show();
        action.prepare(item==null?null:OnlineSearchSite.saved(a));
        return action;
    }

    private OnlineImageSearch(Activity a,OnlineSearchImage.Source source,RectF region,BooleanSupplier current) {
        activity=a;
        this.source=source;
        crop=region==null?null:new RectF(region);
        this.current=current;
        panel=new OnlineSearchPanel(a,HELP);
        panel.dialog.setOnDismissListener(d->release());
        var style=panel.style;
        var summary=style.row();
        summary.setPadding(0,style.dp(panel.shortWindow?5:10),0,style.dp(panel.shortWindow?2:7));
        thumb=new ImageView(a);
        thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
        thumb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        style.surface(thumb,style.tone,5,style.rule);
        int size=style.dp(panel.shortWindow?46:60);
        var layout=new LinearLayout.LayoutParams(size,size);
        layout.setMarginEnd(style.dp(12));
        summary.addView(thumb,layout);
        var info=TagUi.column(a);
        info.addView(style.text(crop!=null?"仅框选区域":source.id()==0?"分享的图片":"当前图片",15,style.ink,true));
        status=style.text("",13,style.muted,false);
        status.setPadding(0,style.dp(4),0,0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(status);
        summary.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        panel.body.addView(summary);
        progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        panel.body.addView(progress,new LinearLayout.LayoutParams(-1,style.dp(4)));
        choices=TagUi.column(a);
        panel.body.addView(choices);
        remember=new CheckBox(a);
        remember.setText(R.string.online_search_remember);
        ActionStyle.toggle(remember);
        var param=new LinearLayout.LayoutParams(-2,-2);
        param.topMargin=style.dp(6);
        if (source.id()>0) panel.body.addView(remember,param);
        warning=style.text("",13,style.ink,false);
        warning.setPadding(0,style.dp(5),0,0);
        var bottom=panel.footer(warning);
        retry=style.footerAction(bottom,"重试",true,()->prepare(null));
        dismiss=style.footerAction(bottom,"取消",false,this::cancel);
    }

    // Retry always returns to the picker, never resends an earlier choice.
    private void prepare(OnlineSearchSite preferred) {
        if (!valid()) return;
        sending=false;
        retry.setVisibility(View.GONE);
        dismiss.setText(R.string.common_cancel);
        remember.setEnabled(true);
        choices.removeAllViews();
        remember.setVisibility(View.GONE);
        remember.setChecked(false);
        thumb.setVisibility(preferred==null?View.VISIBLE:View.GONE);
        status.setText(R.string.online_search_preparing);
        progress.setVisibility(View.VISIBLE);
        warning.setText(preferred==null?activity.getString(R.string.online_search_notice,"")
                :activity.getString(R.string.online_search_direct,preferred.label));
        int edge=panel.style.dp(80);
        work=WORK.submit(()->{
            try {
                var image=OnlineSearchImage.prepare(activity,source,crop);
                boolean lens=SearchHandoff.lens(activity)!=null;
                boolean web=SearchHandoff.webAvailable(activity);
                if (!web && !lens) {
                    error(preferred==OnlineSearchSite.LENS?SearchHandoff.NO_LENS:SearchHandoff.NO_BROWSER);
                    return;
                }
                var effective=OnlineSearchSite.effective(preferred,lens);
                boolean direct=effective!=null && image.verified() && (effective==OnlineSearchSite.LENS || web);
                OnlineSearchImage.checkCancelled();
                Bitmap preview=direct?null:thumbnail(image,edge);
                if (!direct && preview==null) throw new IOException();
                activity.runOnUiThread(()->{
                    if (!valid()) { if (preview!=null) preview.recycle(); return; }
                    copy=image;
                    if (direct) submit(preferred,true);
                    else choose(preview,web,lens,preferred);
                });
            } catch (ImageSearchPixels.Animated e) {
                error("网络搜图仅支持静态图片。");
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                error(OnlineSearchImage.UNAVAILABLE.equals(e.getMessage())?OnlineSearchImage.UNAVAILABLE:
                        "无法生成图片副本。请检查原图及读取权限。");
            }
        });
    }

    private void choose(Bitmap preview,boolean web,boolean lens,OnlineSearchSite preferred) {
        progress.setVisibility(View.GONE);
        thumb.setVisibility(View.VISIBLE);
        thumb.setImageBitmap(preview);
        status.setText(activity.getString(R.string.online_search_copy,copy.width(),copy.height(),(copy.jpeg().length+999)/1000));
        if (web) panel.group(choices,"二次元插画",site->submit(site,false),OnlineSearchSite.SAUCE,OnlineSearchSite.IQDB);
        if (lens) panel.group(choices,"综合搜索",site->submit(site,false),OnlineSearchSite.LENS);
        remember.setVisibility(source.id()>0 && copy.verified()?View.VISIBLE:View.GONE);
        String reason=source.id()>0 && !copy.verified()?"无法核实完整文件信息，请核对预览。\n"
                :preferred!=null?"默认服务不可用，请重新选择。\n":"";
        warning.setText(activity.getString(R.string.online_search_notice,reason));
    }

    static Bitmap thumbnail(OnlineSearchImage.Copy copy,int edge) {
        var options=new BitmapFactory.Options();
        options.inSampleSize=1;
        while(Math.max(copy.width(),copy.height())/options.inSampleSize>2*edge) options.inSampleSize*=2;
        return BitmapFactory.decodeByteArray(copy.jpeg(),0,copy.jpeg().length,options);
    }

    private void submit(OnlineSearchSite site,boolean automatic) {
        if (sending || !valid() || copy==null) return;
        sending=true;
        remember.setEnabled(false);
        for (int i=0;i<choices.getChildCount();i++) {
            if (choices.getChildAt(i) instanceof SearchWrap group)
                for (int j=0;j<group.getChildCount();j++) group.getChildAt(j).setEnabled(false);
        }
        status.setText(R.string.online_search_recheck);
        progress.setVisibility(View.VISIBLE);
        work=WORK.submit(()->{
            try {
                var target=SearchHandoff.resolve(activity,site);
                if (!source.requireTransferable(activity) && automatic) {
                    activity.runOnUiThread(()->prepare(null));
                    return;
                }
                OnlineSearchImage.checkCancelled();
                activity.runOnUiThread(()->launch(target,automatic));
            } catch (IOException | RuntimeException e) {
                String detail=e.getMessage();
                error(SearchHandoff.NO_BROWSER.equals(detail)||SearchHandoff.NO_LENS.equals(detail)
                        ?detail:OnlineSearchImage.UNAVAILABLE);
            }
        });
    }

    private void launch(SearchHandoff.Target target,boolean automatic) {
        if (!valid()) return;
        if (automatic && target.site()!=OnlineSearchSite.saved(activity)) { prepare(null); return; }
        try {
            handoff=SearchHandoff.issue(activity,target,source,copy,automatic);
            activity.startActivity(target.intent(handoff));
        } catch (RuntimeException failure) {
            revoke();
            error("无法打开所选服务。请检查应用是否可用。");
            return;
        }
        if (!automatic && remember.isChecked()) OnlineSearchSite.remember(activity,target.site());
        cancel();
    }

    private boolean valid() {
        if (closed || !panel.dialog.isShowing()) return false;
        if (!activity.isFinishing() && !activity.isDestroyed() && current.getAsBoolean()) return true;
        cancel();
        return false;
    }

    private void error(String message) {
        activity.runOnUiThread(()->{
            if (!valid()) return;
            copy=null;
            sending=false;
            thumb.setImageDrawable(null);
            thumb.setVisibility(View.GONE);
            choices.removeAllViews();
            remember.setVisibility(View.GONE);
            progress.setVisibility(View.GONE);
            status.setText(message);
            warning.setText(R.string.online_search_not_sent);
            dismiss.setText(R.string.common_close);
            retry.setVisibility(View.VISIBLE);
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
        if (panel.dialog.isShowing()) panel.dialog.dismiss();
    }

    private void revoke() {
        if (handoff!=null) {
            SearchHandoff.revoke(activity,handoff);
            handoff=null;
        }
    }

    public void close() {
        cancel();
        revoke();
    }
}
