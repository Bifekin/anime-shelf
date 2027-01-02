package com.animeshelf.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.PointerIcon;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.YearMonth;
import java.util.Locale;

import static com.animeshelf.app.LibraryInsights.Bucket.*;

/** One native view per selectable category or month, independent of library size. */
final class InsightsReport {
    private final LibraryInsightsActivity host;
    private final SearchStyle ui;
    private final LibraryInsights.Snapshot report;
    private final int accent,muted,subtle;
    private final long total;
    private final boolean wide,large;
    private final PeriodButton[] columns;
    private TextView selection;

    InsightsReport(LibraryInsightsActivity host,SearchStyle ui,LibraryInsights.Snapshot report){
        this.host=host;
        this.ui=ui;
        this.report=report;
        columns=new PeriodButton[report.periods.size()];
        total=report.count(ALL);
        boolean light=Ui.isLight(host);
        accent=GalleryPalette.readable(ui.accent,ui.bg,light);
        muted=GalleryPalette.readable(ui.muted,ui.bg,light);
        int color=GalleryPalette.opaqueBlend(ui.bg,accent,.58f);
        for(int amount=63;amount<=98&&androidx.core.graphics.ColorUtils.calculateContrast(color,ui.bg)<3;amount+=5)
            color=GalleryPalette.opaqueBlend(ui.bg,accent,amount/100f);
        subtle=color;
        var config=host.getResources().getConfiguration();
        wide=config.screenWidthDp>=700&&config.fontScale<=1.4f;
        large=config.fontScale>1.18f||config.screenWidthDp<350;
    }

    void show(LinearLayout body,YearMonth chosen){
        LinearLayout overview=body,details=body;
        if(wide){
            var split=row();
            split.setGravity(Gravity.TOP);
            overview=TagUi.column(host);
            details=TagUi.column(host);
            split.addView(overview,Ui.lp(0,-2,1));
            var gap=Ui.lp(0,-2,1);
            gap.setMarginStart(dp(36));
            split.addView(details,gap);
            body.addView(split,Ui.lp(-1,-2));
        }
        inventory(overview);
        trend(overview,chosen);
        organize(details);
        LinearLayout collection=wide?overview:details;

        heading(collection,"收藏与堆叠");
        item(collection,FAVORITES,FAVORITES.label,null);
        item(collection,STACKED,STACKED.label,Ui.integer(report.stacks)+" 组");

        heading(details,"评分分布");
        for(var key:new LibraryInsights.Bucket[]{FIVE,FOUR,THREE,TWO,ONE,UNRATED})rating(details,key);
    }

    private int dp(int v){return ui.dp(v);}
    private LinearLayout row(){
        var layout=new LinearLayout(host);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setBaselineAligned(false);
        return layout;
    }

    private TextView text(String label,int size,int color,boolean bold){
        var t=new TextView(host);
        t.setIncludeFontPadding(false);
        t.setTextSize(size);
        t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        t.setFontFeatureSettings("tnum");
        t.setText(label);
        return t;
    }

    private TextView heading(LinearLayout parent,String label){
        var title=text(label,16,accent,true);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        var line=row();
        line.setBackground(ui.shape(GalleryPalette.opaqueBlend(ui.bg,accent,.09f),5,0));
        line.setPaddingRelative(dp(10),dp(6),dp(10),dp(6));
        line.addView(title,Ui.lp(0,-2,1));
        var lp=Ui.lp(-1,-2);
        if(parent.getChildCount()>0)lp.topMargin=dp(14);
        lp.bottomMargin=dp(4);
        parent.addView(line,lp);
        return title;
    }

    private static final View.AccessibilityDelegate BUTTON=new View.AccessibilityDelegate(){
        @Override public void onInitializeAccessibilityNodeInfo(View v,AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(v,info);
            info.setClassName(Button.class.getName());
        }
    };

    private void action(View view,String description,Runnable click){
        view.setContentDescription(description);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if(click==null)return;
        view.setFocusable(true);
        view.setPointerIcon(PointerIcon.getSystemIcon(host,PointerIcon.TYPE_HAND));
        view.setAccessibilityDelegate(BUTTON);
        ui.surface(view,0,4,0);
        view.setOnClickListener(v->click.run());
    }

    private void link(LinearLayout line,LibraryInsights.Bucket key,String description){
        long count=report.count(key);
        View arrow=ui.glyph("next",muted,14,18);
        if(count==0)arrow.setVisibility(View.INVISIBLE);
        line.addView(arrow);
        action(line,description,count==0?null:()->host.open(report,report.query(key),key.label));
    }

    private void addCell(LinearLayout line,String label,float weight,int size,int color,boolean bold,boolean right){
        var t=text(label,size,color,bold);
        t.setGravity(right?Gravity.END:Gravity.START);
        if(right){
            t.setMaxLines(1);
            t.setAutoSizeTextTypeUniformWithConfiguration(11,size,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        line.addView(t,Ui.lp(0,-2,weight));
    }

    private void inventory(LinearLayout parent){
        heading(parent,"图库概览");
        var headers=row();
        headers.setMinimumHeight(dp(26));
        addCell(headers,report.gate.hidden()?"含隐藏项":"全部媒体",1,12,muted,false,false);
        addCell(headers,"文件数",1.13f,12,muted,false,true);
        addCell(headers,"已知大小",1.38f,12,muted,false,true);
        headers.setPadding(0,0,dp(18),0);
        parent.addView(headers,Ui.lp(-1,-2));
        kind(parent,ALL,report.bytes());
        kind(parent,IMAGES,report.imageBytes);
        kind(parent,VIDEOS,report.videoBytes);
        if(report.count(SIZE_UNKNOWN)>0)item(parent,SIZE_UNKNOWN,"大小未知",null);
    }

    private void kind(LinearLayout parent,LibraryInsights.Bucket key,long bytes){
        var line=row();
        long count=report.count(key);
        boolean all=key==ALL;
        String label=all?"合计":key.label;
        String size=bytes==0&&count>0?"未知":Ui.size(bytes);
        line.setMinimumHeight(dp(all?46:37));
        addCell(line,label,1,all?16:14,ui.ink,all,false);
        addCell(line,Ui.integer(count),1.13f,all?(large?18:22):15,all?accent:ui.ink,true,true);
        addCell(line,size,1.38f,all?15:13,all?ui.ink:muted,all,true);
        link(line,key,key.label+"，"+Ui.integer(count)+" 个文件，已知大小 "+size);
        parent.addView(line,Ui.lp(-1,-2));
    }

    private void trend(LinearLayout parent,YearMonth chosen){
        var title=heading(parent,"收录趋势");
        selection=text("",14,ui.ink,true);
        selection.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        selection.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        selection.setCompoundDrawablePadding(dp(2));
        if(large){
            selection.setMinimumHeight(dp(34));
            parent.addView(selection,Ui.lp(-1,-2));
        }else ((LinearLayout)title.getParent()).addView(selection,Ui.lp(-2,-2));
        var options=new SearchWrap(host);
        options.setPadding(0,dp(4),0,0);
        for(var span:LibraryInsights.Span.values()){
            var option=ui.action(options,span.label,()->{
                if(!host.changeSpan(span))return;
                for(int i=0;i<options.getChildCount();i++)
                    rangeStyle((TextView)options.getChildAt(i),i==span.ordinal());
                selection.setText("正在统计…");
                selection.setContentDescription("正在统计"+span.label);
                selection.setEnabled(false);
                selection.setCompoundDrawables(null,null,null,null);
                for(var column:columns)column.setEnabled(false);
            });
            rangeStyle(option,span==host.span());
        }
        parent.addView(options,Ui.lp(-1,-2));
        long peak=0;
        for(var month:report.periods)peak=Math.max(peak,month.count());
        var chart=row();
        parent.addView(chart,Ui.lp(-1,-2));
        for(int i=0;i<columns.length;i++){
            var month=report.periods.get(i);
            var button=columns[i]=new PeriodButton(month,peak);
            chart.addView(button,Ui.lp(0,-2,1));
        }
        for(var month:report.periods)if(month.month().equals(chosen))select(month);
        item(parent,TIME_UNKNOWN,TIME_UNKNOWN.label,null);
    }

    private void rangeStyle(TextView option,boolean selected){
        ui.choice(option,selected);
        int padding=dp(large?6:8);
        option.setPaddingRelative(padding,0,padding,0);
    }

    private void select(LibraryInsights.Period month){
        host.choose(month.month());
        for(var button:columns){
            boolean active=month.equals(button.month);
            button.setSelected(active);
            button.setTextColor(active?accent:muted);
            button.invalidate();
        }
        String label=month.label()+"  "+Ui.integer(month.count())+" 个";
        selection.setText(label);
        var arrow=ui.drawable("next",accent);
        arrow.setBounds(0,0,dp(14),dp(14));
        selection.setCompoundDrawablesRelative(null,null,month.count()>0?arrow:null,null);
        selection.setOnClickListener(null);
        selection.setClickable(false);
        selection.setFocusable(false);
        selection.setAccessibilityDelegate(null);
        selection.setPointerIcon(null);
        selection.setBackground(null);
        action(selection,label,month.count()==0?null:()->open(month));
    }

    private void open(LibraryInsights.Period month){
        host.open(report,report.query(month),month.label()+"收录");
    }

    private final class PeriodButton extends TextView {
        final LibraryInsights.Period month;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final float fraction;

        PeriodButton(LibraryInsights.Period entry,long peak){
            super(InsightsReport.this.host);
            month=entry;
            fraction=peak==0?0:(float)entry.count()/peak;
            setGravity(Gravity.CENTER_HORIZONTAL|Gravity.BOTTOM);
            setIncludeFontPadding(false);
            setTextSize(12);
            setFontFeatureSettings("tnum");
            int year=entry.month().getYear();
            setText(!entry.annual()?String.valueOf(entry.month().getMonthValue()):
                    columns.length<=5||!large?String.valueOf(year):String.format(Locale.ROOT,"%02d",year%100));
            setMaxLines(1);
            setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            String label=entry.label()+"收录 "+Ui.integer(entry.count())+" 个";
            action(this,label,()->{
                select(entry);
                if(entry.count()>0)open(entry);
            });
            setTooltipText(label);
            setPadding(0,dp(84),0,dp(5));
        }

        @Override protected void onDraw(Canvas canvas){
            float bottom=dp(77);
            float h=month.count()==0?dp(1):Math.max(dp(3),dp(69)*fraction);
            float center=getWidth()*.5f;
            float half=Math.min(dp(13),getWidth()*.31f);
            paint.setColor(isSelected()?accent:month.count()==0?ui.outline:subtle);
            float radius=Math.min(h*.5f,dp(2));
            canvas.drawRoundRect(center-half,bottom-h,center+half,bottom,radius,radius,paint);
            if(isSelected())canvas.drawRoundRect(center-half,getHeight()-dp(2),center+half,getHeight(),dp(1),dp(1),paint);
            super.onDraw(canvas);
        }
    }

    private void item(LinearLayout parent,LibraryInsights.Bucket key,String title,String extra){
        var line=row();
        long count=report.count(key);
        line.setMinimumHeight(dp(40));
        line.addView(text(title,14,ui.ink,false),Ui.lp(0,-2,1));
        if(extra!=null){
            var note=text(extra,13,muted,false);
            note.setPadding(0,0,dp(12),0);
            line.addView(note,Ui.lp(-2,-2));
        }
        line.addView(text(Ui.integer(count),15,count>0?ui.ink:muted,true),Ui.lp(-2,-2));
        link(line,key,title+"，"+(extra==null?"":extra+"，")+Ui.integer(count)+" 个文件");
        parent.addView(line,Ui.lp(-1,-2));
    }

    private void organize(LinearLayout parent){
        heading(parent,"待整理");
        long tagged=report.count(TAGGED);
        String share=String.format(Locale.ROOT,"%.1f%%",100d*tagged/total);
        if(tagged<total&&"100.0%".equals(share))share=">99.9%";
        if(tagged>0&&"0.0%".equals(share))share="<0.1%";
        item(parent,TAGGED,"正式标签覆盖",share);
        parent.addView(new Meter(tagged),Ui.lp(-1,dp(4)));
        item(parent,UNTAGGED,"无标签",null);
        item(parent,UNSAVED,"XMP 待处理",null);
        var strip=row();
        strip.setBackground(ui.shape(ui.tone,5,0));
        for(var key:new LibraryInsights.Bucket[]{PENDING,CONFLICT,FAILED}){
            var cell=TagUi.column(host);
            long n=report.count(key);
            cell.setGravity(Gravity.CENTER);
            cell.setMinimumHeight(dp(57));
            int color=n==0?muted:key==FAILED?SettingsUi.dangerColor(host):key==CONFLICT
                    ?SettingsUi.skippedColor(host):ui.ink;
            var count=text(Ui.integer(n),15,GalleryPalette.readable(color,ui.tone,Ui.isLight(host)),true);
            count.setPadding(0,0,0,dp(2));
            cell.addView(count,Ui.lp(-2,-2));
            cell.addView(text(key.label,12,muted,false),Ui.lp(-2,-2));
            String label="XMP "+key.label;
            action(cell,label+"，"+Ui.integer(n)+" 个文件",n==0?null:()->host.open(report,report.query(key),label));
            strip.addView(cell,Ui.lp(0,-2,1));
        }
        parent.addView(strip,Ui.lp(-1,-2));
    }

    private void rating(LinearLayout parent,LibraryInsights.Bucket key){
        long count=report.count(key);
        var line=row();
        line.setMinimumHeight(dp(38));
        line.addView(text(key.label,14,ui.ink,false),Ui.lp(dp(large?78:62),-2));
        line.addView(new Meter(count),Ui.lp(0,dp(6),1));
        var number=text(Ui.integer(count),14,count>0?ui.ink:muted,true);
        number.setGravity(Gravity.END);
        number.setMinWidth(dp(large?86:72));
        line.addView(number,Ui.lp(-2,-2));
        link(line,key,key.label+"，"+Ui.integer(count)+" 个文件");
        parent.addView(line,Ui.lp(-1,-2));
    }

    private final class Meter extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final float fraction;
        Meter(long count){
            super(InsightsReport.this.host);
            fraction=(float)count/total;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas canvas){
            float h=getHeight(),w=getWidth();
            paint.setColor(ui.rule);
            canvas.drawRoundRect(0,0,w,h,h/2,h/2,paint);
            if(fraction>0){
                paint.setColor(accent);
                canvas.drawRoundRect(0,0,Math.max(1,w*fraction),h,h/2,h/2,paint);
            }
        }
    }
}
