package com.animeshelf.app;

import android.content.res.ColorStateList;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.ProgressBar;
import android.widget.TextView;

/** One group is counted only once, even if it performs multiple file operations. */
final class BatchProgressView {
    final LinearLayout root;
    private final ProgressBar bar;
    private final boolean compact;
    private final TextView count,percent,groups,files,detail;

    BatchProgressView(SearchStyle ui){
        root=TagUi.column(ui.a);
        compact=ui.narrow||ui.large;
        root.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(4));
        var row=ui.row();
        count=ui.text("",15,ui.ink,true);
        percent=ui.text("",16,ui.accent,true);
        row.addView(count,new LayoutParams(0,-2,1));
        percent.setPaddingRelative(ui.dp(10),0,0,0);
        row.addView(percent);
        root.addView(row);
        bar=new ProgressBar(ui.a,null,android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(ui.accent));
        bar.setIndeterminateTintList(ColorStateList.valueOf(ui.accent));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(ui.rule));
        var lp=new LayoutParams(-1,ui.dp(10));
        lp.topMargin=ui.dp(10);
        lp.bottomMargin=ui.dp(8);
        root.addView(bar,lp);
        groups=ui.text("",14,ui.ink,false);
        files=ui.text("",14,ui.ink,false);
        detail=ui.text("",13,ui.muted,false);
        for(var line:new TextView[]{groups,files,detail}){
            line.setPadding(0,ui.dp(4),0,ui.dp(2));
            root.addView(line);
        }
        render(null,false);
    }

    private static void line(TextView view,String value){
        view.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);
        view.setText(value);
    }

    void render(QuickStack.Progress p,boolean stopping){
        boolean known=p!=null&&p.total()>0;
        bar.setIndeterminate(!known);
        if(known){
            bar.setMax(p.total());
            bar.setProgress(p.completed());
        }
        count.setText(known?(compact?"":"已处理 ")+p.completed()+" / "+p.total()+" 组":
                p!=null&&!p.detail().isEmpty()?p.detail():"正在核对整理范围…");
        line(percent,known?(100L*p.completed()/p.total())+"%":"");
        line(groups,!known?"":"已堆叠 "+p.stacked()+" 组"+(p.skipped()>0?"  ·  跳过 "+p.skipped()+" 组":""));
        String moved=known&&p.moved()>0?"已移动 "+p.moved()+" 张":"";
        String trashed=known&&p.trashed()>0?"已回收 "+p.trashed()+" 张":"";
        line(files,moved+(moved.isEmpty()||trashed.isEmpty()?"":"  ·  ")+trashed);
        line(detail,stopping?"正在安全停止，已完成的操作会保留":known?p.detail():"");
    }
}
