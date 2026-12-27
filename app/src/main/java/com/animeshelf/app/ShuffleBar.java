package com.animeshelf.app;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Two short lines keep the progress readable without squeezing the viewer action icons. */
final class ShuffleBar {
    private final ViewerActivity owner;
    private final TextView source,progress;
    private final LinearLayout end;

    ShuffleBar(ViewerActivity host) {
        owner=host;
        var bar=(LinearLayout)host.findViewById(R.id.viewerToolbar);
        int ink=GalleryTone.barInk(host.barColor());
        source=host.findViewById(R.id.title);
        progress=host.findViewById(R.id.counter);
        int pos=bar.indexOfChild(source);
        bar.removeView(source);
        bar.removeView(progress);
        LinearLayout caption=TagUi.column(host);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        source.setTextSize(15);
        source.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        source.setIncludeFontPadding(false);
        progress.setPadding(0,Ui.dp(host,1),0,0);
        progress.setIncludeFontPadding(false);
        progress.setSingleLine(true);
        progress.setTextSize(12);
        progress.setAutoSizeTextTypeUniformWithConfiguration(9,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        caption.addView(source,Ui.lp(-1,-2));
        caption.addView(progress,Ui.lp(-1,Ui.dp(host,20)));
        source.setText("随机浏览");
        MarqueeTitleUi.disable(source);
        bar.addView(caption,pos,Ui.lp(0,-2,1));

        var bottom=(LinearLayout)host.findViewById(R.id.viewerBottom);
        end=new LinearLayout(host);
        end.setBackgroundColor(host.barColor());
        end.setGravity(Gravity.CENTER_VERTICAL);
        end.setPadding(Ui.dp(host,12),0,Ui.dp(host,4),0);
        var label=new TextView(host);
        label.setText("这一轮已看完");
        label.setTextSize(13);
        label.setTextColor(Ui.alpha(ink,215));
        end.addView(label,Ui.lp(0,-2,1));
        button("返回",ink,host::finish);
        if(!host.shuffle.state.session.child)button("再来一轮",ink,host.shuffle::another);
        end.setVisibility(View.GONE);
        bottom.addView(end,bottom.indexOfChild(host.findViewById(R.id.viewerActionBar)),Ui.lp(-1,-2));
    }

    private void button(String label,int ink,Runnable click) {
        var button=new TextView(owner);
        button.setText(label);
        button.setTextSize(14);
        button.setTextColor(ink);
        button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        int space=Ui.dp(owner,10);
        button.setPadding(space,space,space,space);
        android.util.TypedValue value=new android.util.TypedValue();
        owner.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,value,true);
        button.setBackgroundResource(value.resourceId);
        button.setOnClickListener(v->click.run());
        end.addView(button,Ui.lp(-2,-2));
    }

    void loading(boolean fresh) {
        end.setVisibility(View.GONE);
        if (fresh) progress.setText("正在准备图片…");
    }
    void position(int index,int count) {
        source.setText("随机浏览");
        progress.setText(String.format(java.util.Locale.ROOT,"%d / %d",index+1,count));
    }
    void visible(boolean controls,boolean finished) {
        end.setVisibility(controls && finished?View.VISIBLE:View.GONE);
        // On short windows reserve space for the controls before measuring long paths and tags.
        int reserved=Ui.dp(owner,64);
        if (controls) {
            reserved+=Ui.dp(owner,52+(finished?48:0));
            for (int id:new int[]{R.id.viewerStackStrip,R.id.viewerFilmstrip}) {
                View strip=owner.findViewById(id);
                if (strip!=null && strip.getVisibility()==View.VISIBLE)
                    reserved+=Math.max(Ui.dp(owner,64),strip.getLayoutParams().height);
            }
        }
        ((ViewerInformation)owner.findViewById(R.id.viewerInformation)).videoInsets(reserved,0);
    }
}
