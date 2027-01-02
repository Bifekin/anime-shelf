package com.animeshelf.app;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;

/** A visit owns its numbers. Only the interval, selection and scroll offset survive a window change. */
public final class LibraryInsightsActivity extends BaseGalleryActivity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable start=this::read;
    private SearchStyle ui;
    private ScrollView scroll;
    private ImageButton refresh;
    private LinearLayout body;
    private AppDatabase db;
    private CancellationSignal reading;
    private LibraryInsights.Snapshot current;
    private boolean resumed;
    private long visibility;
    private int offset;
    private YearMonth selected;
    private LibraryInsights.Span span=LibraryInsights.Span.MONTHS;

    @Override protected boolean themeArtRestricted(){return true;}

    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);
        super.onCreate(state);
        if(state!=null){
            offset=state.getInt("offset");
            span=LibraryInsights.Span.valueOf(state.getString("span",span.name()));
            if(state.containsKey("month"))selected=YearMonth.parse(state.getString("month"));
        }
        ui=new SearchStyle(this);
        db=AppDatabase.get(this);
        var root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        var bar=SettingsUi.toolbar(this,getString(R.string.nav_dest_insights));
        ui.icon(bar,"help","统计说明",Color.WHITE,this::help);
        refresh=ui.icon(bar,"sync","刷新统计",Color.WHITE,()->reload(false));
        root.addView(bar);
        var frame=new FrameLayout(this);
        root.addView(frame,Ui.lp(-1,0,1));
        scroll=new ScrollView(this);
        scroll.setSaveEnabled(false);
        scroll.setClipToPadding(false);
        int width=getResources().getConfiguration().screenWidthDp>1000?ui.dp(1000):-1;
        frame.addView(scroll,new FrameLayout.LayoutParams(width,-1,Gravity.CENTER_HORIZONTAL));
        body=TagUi.column(this);
        body.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(24));
        scroll.addView(body);
        setContentView(root);
        Ui.pageChrome(this,getWindow(),root,ui.bg);
    }

    private void help(){
        ContextHelp.explain(this,"图库统计",
                "按「全部媒体」中当前可访问的文件统计。堆叠内逐张计数，只有一张可见的堆叠也计一组。显示隐藏媒体时，统计随之更新。\n\n"
                +"大小来自图库记录，未知大小不计入合计。收录趋势可切换近 12 个月或近 3、5、10 年，按本地自然月或自然年统计，包含当月或当年，截至刷新时刻。点有数据的柱或带箭头的数字查看平铺列表。\n\n"
                +"已标注指至少有一个正式标签，模型候选不算。XMP 待处理包含待保存、冲突和失败，等待文件任务的项目计入待保存。",
                AppGuideActivity.Topic.LIBRARY);
    }

    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        reload(false);
    }

    @Override protected void onPause(){
        resumed=false;
        clear();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("span",span.name());
        state.putInt("offset",current==null?offset:scroll.getScrollY());
        if(selected!=null)state.putString("month",selected.toString());
        super.onSaveInstanceState(state);
    }

    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(resumed&&(visibility!=HiddenPrefs.visibilityRevision()||AppLockManager.needsUnlock(this)))reload(false);
    }

    @Override protected void onFilesChanged(){
        if(resumed)reload(true);
    }

    private void clear(){
        main.removeCallbacks(start);
        if(reading!=null)reading.cancel();
        reading=null;
        if(current!=null)offset=scroll.getScrollY();
        current=null;
        body.removeAllViews();
    }

    private void reload(boolean coalesce){
        clear();
        visibility=HiddenPrefs.visibilityRevision();
        if(!active())return;
        refresh.setEnabled(false);
        refresh.setAlpha(.45f);
        status("正在统计图库…",null,false);
        if(coalesce)main.postDelayed(start,120);else read();
    }

    private boolean active(){
        return resumed&&!themeRestarting()&&!isFinishing()&&!isDestroyed()&&!AppLockManager.needsUnlock(this);
    }

    private void read(){
        if(!active())return;
        var requested=span;
        CancellationSignal stop=reading=new CancellationSignal();
        TaskUi.albumReadWorker.execute(()->{
            if(stop.isCanceled())return;
            try{
                var report=LibraryInsights.read(db,Instant.now(),ZoneId.systemDefault(),stop,requested);
                if(!stop.isCanceled())main.post(()->publish(stop,report));
            }catch(RuntimeException failure){
                if(!stop.isCanceled())main.post(()->publish(stop,null));
            }
        });
    }

    private void publish(CancellationSignal stop,LibraryInsights.Snapshot report){
        if(stop!=reading||stop.isCanceled()||!active())return;
        reading=null;
        refresh.setEnabled(true);
        refresh.setAlpha(1f);
        if(current!=null)offset=scroll.getScrollY();
        current=null;
        body.removeAllViews();
        if(report==null||!report.gate.current(db)){
            status("暂时无法统计图库","请检查媒体访问权限，或在图库更新后重试。",true);
            return;
        }
        current=report;
        if(report.count(LibraryInsights.Bucket.ALL)==0){
            offset=0;
            status("当前没有可统计的媒体","请检查照片或目录的读取权限，扫描图库后刷新。",false);
            return;
        }
        var months=report.periods;
        if(selected==null||selected.isBefore(months.get(0).month())||selected.isAfter(months.get(months.size()-1).month()))
            selected=months.get(months.size()-1).month();
        new InsightsReport(this,ui,report).show(body,selected);
        // Restore after layout, never after a different report has replaced this one.
        if(offset>0)body.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                v.removeOnLayoutChangeListener(this);
                if(current==report)scroll.scrollTo(0,offset);
            }
        });
    }

    private void status(String title,String hint,boolean retry){
        var label=Ui.title(this,title,16);
        label.setTextColor(ui.ink);
        label.setPadding(0,ui.dp(20),0,ui.dp(6));
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(label);
        if(hint!=null){
            var info=Ui.muted(this,hint);
            info.setTextColor(ui.muted);
            info.setPadding(0,0,0,ui.dp(14));
            body.addView(info);
        }
        if(retry){
            var button=Ui.button(this,"重试");
            ActionStyle.primary(button);
            button.setOnClickListener(v->reload(false));
            body.addView(button,Ui.lp(-2,-2));
        }
    }

    LibraryInsights.Span span(){return span;}

    boolean changeSpan(LibraryInsights.Span next){
        if(!active()||span==next||current==null)return false;
        if(!current.gate.current(db)){reload(false);return false;}
        // Keep the other sections and scroll position stable during a range change.
        if(reading!=null)reading.cancel();
        span=next;
        selected=null;
        refresh.setEnabled(false);
        refresh.setAlpha(.45f);
        read();
        return true;
    }

    void choose(YearMonth month){selected=month;}

    void open(LibraryInsights.Snapshot report,LibraryQuery query,String label){
        if(!active()||current!=report)return;
        if(!report.gate.current(db)){reload(false);return;}
        startActivity(new Intent(this,GalleryActivity.class).putExtra("title",label)
                .putExtra("query",query.json()).putExtra("reviewEpoch",report.gate.epoch()));
    }
}
