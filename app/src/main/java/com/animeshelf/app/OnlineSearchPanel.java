package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.function.Consumer;

/** Shared compact layout. The preference dialog owns no image, task or browser grant. */
public final class OnlineSearchPanel {
    final SearchStyle style;
    final boolean shortWindow;
    private final LinearLayout frame;
    final LinearLayout body;
    final AlertDialog dialog;

    OnlineSearchPanel(Activity a,String help) {
        style=new SearchStyle(a);
        var config=a.getResources().getConfiguration();
        shortWindow=config.screenWidthDp>=400 && config.screenHeightDp<460;
        frame=TagUi.column(a);
        int vertical=style.dp(shortWindow?8:12);
        frame.setPadding(style.dp(16),vertical,style.dp(16),vertical);
        body=TagUi.column(a);
        var title=style.row();
        title.addView(style.text("网络搜图",19,style.ink,true));
        if (help!=null) title.addView(ContextHelp.tip(a,"网络搜图",help));
        body.addView(title);
        var scroll=new ScrollView(a);
        scroll.addView(body);
        // Short windows scroll the choices, never the disclosure or the dismissal action.
        frame.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        dialog=new GalleryDialogBuilder(a).setView(frame).create();
    }

    void show() {
        dialog.show();
        style.centeredPanel(dialog);
        dialog.getWindow().setLayout(Math.min(style.dp(420),style.a.getResources().getDisplayMetrics().widthPixels),-2);
    }

    SearchWrap footer(TextView notice) {
        var buttons=new SearchWrap(style.a,Gravity.END);
        if (notice!=null && shortWindow) {
            var bar=style.row();
            bar.setPadding(0,style.dp(8),0,0);
            var label=new LinearLayout.LayoutParams(0,-2,1);
            label.setMarginEnd(style.dp(8));
            bar.addView(notice,label);
            bar.addView(buttons,new LinearLayout.LayoutParams(-2,-2));
            frame.addView(bar);
        } else {
            if (notice!=null) frame.addView(notice);
            buttons.setPadding(0,style.dp(8),0,0);
            frame.addView(buttons);
        }
        return buttons;
    }

    void group(LinearLayout parent,String title,Consumer<OnlineSearchSite> select,OnlineSearchSite... sites) {
        var heading=style.text(title,13,style.muted,true);
        heading.setAccessibilityHeading(true);
        var row=new SearchWrap(style.a);
        for (var site:sites) {
            var choice=style.action(row,site.label+" ↗",()->select.accept(site));
            style.tool(choice,null,false);
            choice.setContentDescription("向 "+site.label+" 发送搜图副本");
        }
        if (shortWindow) {
            var band=style.row();
            band.setPadding(0,style.dp(5),0,0);
            int labelWidth=(int)Math.ceil(heading.getPaint().measureText("二次元插画"))+style.dp(10);
            band.addView(heading,new LinearLayout.LayoutParams(labelWidth,-2));
            band.addView(row,new LinearLayout.LayoutParams(0,-2,1));
            parent.addView(band);
        } else {
            heading.setPadding(0,style.dp(7),0,style.dp(5));
            parent.addView(heading);
            parent.addView(row);
        }
    }

    public static void settings(Activity a,Runnable changed) {
        var panel=new OnlineSearchPanel(a,null);
        var style=panel.style;
        var note=style.text("选择默认服务后，点「网络搜图」会直接向该第三方发送图片副本。外部分享和无法核实文件信息的图片仍会先预览。",
                14,style.ink,false);
        note.setPadding(0,style.dp(10),0,style.dp(12));
        panel.body.addView(note);
        var row=new SearchWrap(a);
        panel.body.addView(row);
        Consumer<OnlineSearchSite> choose=site->{
            OnlineSearchSite.remember(a,site);
            if (changed!=null) changed.run();
            panel.dialog.dismiss();
        };
        var message=style.text("Google Lens 暂不可用，使用时询问。偏好已保留，恢复可用后继续默认使用。",13,style.muted,false);
        message.setPadding(0,style.dp(8),0,0);
        panel.body.addView(message);
        Runnable bind=()->{
            var saved=OnlineSearchSite.saved(a);
            boolean lens=SearchHandoff.lens(a)!=null;
            var selected=OnlineSearchSite.effective(saved,lens);
            row.removeAllViews();
            style.tool(style.action(row,"每次询问",()->choose.accept(null)),null,selected==null);
            for (var site:OnlineSearchSite.values()) {
                if (site==OnlineSearchSite.LENS && !lens) continue;
                style.tool(style.action(row,site.label,()->choose.accept(site)),null,site==selected);
            }
            message.setVisibility(saved==selected?android.view.View.GONE:android.view.View.VISIBLE);
        };
        bind.run();
        style.footerAction(panel.footer(null),"关闭",false,panel.dialog::dismiss);
        panel.show();
        // System settings can disable or restore the receiver while this dialog stays open.
        var observer=row.getViewTreeObserver();
        boolean[] lostFocus={false};
        android.view.ViewTreeObserver.OnWindowFocusChangeListener focus=focused->{
            if(focused&&lostFocus[0]&&panel.dialog.isShowing())bind.run();
            lostFocus[0]=!focused;
        };
        observer.addOnWindowFocusChangeListener(focus);
        panel.dialog.setOnDismissListener(d->{if(observer.isAlive())observer.removeOnWindowFocusChangeListener(focus);});
    }
}
