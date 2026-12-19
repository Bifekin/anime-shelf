package com.animeshelf.app;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import static com.animeshelf.app.AssistCheckSelection.*;

/** Local draft. A cancelled sheet never changes the review, the sample or the saved sort. */
final class AssistReviewFilters {
    private final AssistReviewPane pane;
    private final SearchStyle ui;
    private final LinearLayout body;
    private final List<Runnable> refreshers=new ArrayList<>();
    private int filter,below,sample,order;
    private RadioButton custom;
    private TextView sampleNote,shuffle;
    private final AssistCheckSelection source;
    private final String candidate;
    private final long target;

    AssistReviewFilters(AssistReviewPane pane,boolean scores){
        this.pane=pane;
        ui=new SearchStyle(pane.a);
        source=pane.check;
        candidate=pane.row.key();
        target=pane.target.id();
        filter=source.filter;below=source.below;sample=source.sample;order=source.order;
        body=TagUi.column(pane.a);
        body.setPadding(ui.side,ui.dp(2),ui.side,ui.dp(8));
        group("图片状态",new String[]{"全部图片","仅已选","仅未选","仅未标"},()->filter,i->filter=i);
        if(scores){
            SearchWrap confidence=group("置信度",new String[]{"不限","低于 80%","低于 90%","自定义","抽查"},
                    ()->sample!=0?4:below==0?0:below==80?1:below==90?2:3,this::confidence);
            custom=(RadioButton)confidence.getChildAt(3);
            shuffle=ui.text("换一批",13,ui.accent,false);
            ActionStyle.secondary(shuffle);
            ActionStyle.compactSize(shuffle,0,30);
            shuffle.setOnClickListener(v->{sample++;update();});
            confidence.addView(shuffle);
            sampleNote=ui.text("",12,ui.muted,false);
            sampleNote.setPadding(0,ui.dp(6),0,0);
            body.addView(sampleNote);
            group("图片顺序",new String[]{"低分优先","高分优先","图库原顺序"},()->order,i->order=i);
        }
    }

    private SearchWrap group(String label,String[] names,java.util.function.IntSupplier current,IntConsumer change){
        var title=ui.text(label,14,ui.ink,true);
        title.setAccessibilityHeading(true);
        title.setPadding(0,ui.dp(12),0,ui.dp(6));
        body.addView(title);
        SearchWrap row=new SearchWrap(pane.a,Gravity.START,6);
        body.addView(row,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<names.length;i++){
            int option=i;
            var chip=new RadioButton(pane.a);
            chip.setText(names[i]);
            ActionStyle.similarFilter(chip,false);
            chip.setOnClickListener(v->{change.accept(option);update();});
            row.addView(chip,new LinearLayout.LayoutParams(-2,-2));
            refreshers.add(()->{
                boolean active=option==current.getAsInt();
                if(active!=chip.isSelected()||chip.isChecked()!=active){
                    ActionStyle.similarFilter(chip,active);
                    if(active){
                        var ink=android.content.res.ColorStateList.valueOf(Ui.alpha(ui.onFill,42));
                        chip.setBackground(new android.graphics.drawable.RippleDrawable(ink,ui.shape(ui.fill,2,0),null));
                    }
                }
                chip.setContentDescription(label+" · "+chip.getText());
            });
        }
        return row;
    }

    private void confidence(int option){
        if(option==3){
            pane.choosePercent("低于此置信度",below==0?80:below,p->{
                below=p;sample=0;update();
            });
            return;
        }
        below=option==1?80:option==2?90:0;
        sample=option==4?Math.max(1,sample):0;
    }

    private void update(){
        if(custom!=null){
            custom.setText(below>0&&below!=80&&below!=90?"低于 "+below+"%":"自定义");
            shuffle.setVisibility(sample==0?View.GONE:View.VISIBLE);
            sampleNote.setVisibility(sample==0?View.GONE:View.VISIBLE);
            sampleNote.setText(pane.a.getString(R.string.assist_review_sample,sample));
        }
        refreshers.forEach(Runnable::run);
    }

    void show(){
        update();
        ScrollView scroll=new ScrollView(pane.a);
        scroll.addView(body);
        var dialog=new GalleryDialogBuilder(pane.a).setTitle("筛选图片")
                .setView(scroll).setNeutralButton("重置",null).setNegativeButton("取消",null)
                .setPositiveButton("应用",null).create();
        pane.sheet.navigation.push(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            filter=ALL;sample=below=0;order=pane.check.order;update();
        });
        ui.dialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(ui.accent);
        Button apply=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        apply.setOnClickListener(v->{
            if(!pane.sheet.navigation.top(dialog))return;
            // Reloading after an app switch replaces the view binding, not the user's draft.
            if(pane.loading){
                Ui.toast(pane.a,"当前标签尚不可用，请稍后重试或取消筛选");
                return;
            }
            if(pane.check!=source||!candidate.equals(pane.row.key())||pane.target.id()!=target){
                Ui.toast(pane.a,"核对对象已变化，请重新筛选");
            }else pane.applyFilters(filter,below,sample,order);
            dialog.dismiss();
        });
        ui.surface(apply,ui.fill,4,0);
        apply.setTextColor(ui.onFill);
        apply.setMinimumWidth(ui.dp(56));
        var window=dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(Math.min(ui.dp(560),pane.a.getResources().getDisplayMetrics().widthPixels),-2);
    }
}
