package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;

import java.util.function.IntConsumer;

/** Keeps a separate draft. Neither toggles nor dismissals touch the viewer's current round. */
final class ShufflePanel {
    interface Apply { void apply(boolean favorites, int minRating, boolean independent); }

    private record Options(boolean favorites,int rating,boolean independent) {}
    private final SearchStyle ui;
    private final Options initial;
    private Options draft;
    private Button submit;

    static AlertDialog show(Activity host,String sourceLabel,boolean lockedFavorite,boolean stackOnly,
                            boolean favorites,int rating,boolean independent,int total,Apply callback) {
        var options=new Options(lockedFavorite||favorites,rating,stackOnly||independent);
        var panel=new ShufflePanel(host,options);
        return panel.open(sourceLabel,lockedFavorite,stackOnly,total,-1,callback);
    }

    static AlertDialog grid(Activity host,String label,boolean locked,boolean single,
                            boolean favorites,int rating,boolean independent,int total,int images,Apply apply) {
        return new ShufflePanel(host,new Options(favorites,rating,independent))
                .open(label,locked,single,total,images,apply);
    }

    private boolean grid;

    private ShufflePanel(Activity host,Options initial) {
        ui=new SearchStyle(host);
        this.initial=draft=initial;
    }

    private AlertDialog open(String source,boolean lockedFavorite,boolean stackOnly,int total,int images,Apply callback) {
        grid=images>=0;
        var root=TagUi.column(ui.a);
        var dialog=new GalleryDialogBuilder(ui.a).setView(root).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        var title=ui.row();
        title.setPaddingRelative(ui.dp(10),0,0,0);
        title.addView(ui.glyph("shuffle",ui.accent,20,32));
        var heading=ui.text(ui.str(lockedFavorite?R.string.shuffle_favorites:R.string.shuffle_browse),16,ui.ink,true);
        heading.setAccessibilityHeading(true);
        title.addView(heading,Ui.lp(0,-2,1));
        ui.icon(title,"close","关闭",ui.muted,dialog::cancel);
        root.addView(title);
        ui.line(root,0);

        var scroll=new ScrollView(ui.a);
        var body=TagUi.column(ui.a);
        body.setPadding(ui.side,ui.dp(12),ui.side,ui.dp(14));
        scroll.addView(body);
        root.addView(scroll,Ui.lp(-1,-2,1));

        var origin=ui.text(source,14,ui.ink,true);
        origin.setLineSpacing(0,1.1f);
        body.addView(origin);
        String round="本轮共 "+Ui.integer(total)+" 个位置 · "+(initial.independent()?"每张独立":"每个堆叠占 1 位");
        if(grid)round=initial.independent()?"本轮 "+Ui.integer(images)+" 张图片":
                Ui.integer(images)+" 张图片  ·  本轮 "+Ui.integer(total)+" 项";
        var summary=ui.text(round,13,ui.muted,false);
        summary.setPadding(0,ui.dp(3),0,ui.dp(2));
        body.addView(summary);

        choices(body,"范围",new String[]{"当前范围","只看收藏"},initial.favorites()?1:0,lockedFavorite,
                i->update(new Options(i==1,draft.rating(),draft.independent())));
        choices(body,"评分",new String[]{"不限","4 星及以上","5 星"},initial.rating()==5?2:initial.rating()==4?1:0,false,
                i->update(new Options(draft.favorites(),i==0?0:i+3,draft.independent())));
        choices(body,"堆叠",new String[]{"每叠一张","每张独立"},initial.independent()?1:0,stackOnly,
                i->update(new Options(draft.favorites(),draft.rating(),i==1)));
        var hint=ui.text(stackOnly?"当前只看一叠，按成员随机浏览。"
                :"每叠一张时，从符合条件的成员中随机抽取。",13,ui.muted,false);
        hint.setPadding(0,ui.dp(7),0,0);
        body.addView(hint);

        ui.line(root,0);
        var actions=ui.footer();
        actions.setPadding(ui.side,ui.dp(9),ui.side,ui.dp(10));
        ui.footerAction(actions,"取消",false,dialog::cancel);
        submit=ui.footerAction(actions,"再来一轮",true,()->{
            if(!dialog.isShowing())return;
            dialog.dismiss();
            callback.apply(draft.favorites(),draft.rating(),draft.independent());
        });
        root.addView(actions);
        if(grid)update(initial);
        dialog.show();
        ui.centeredPanel(dialog);
        return dialog;
    }

    private void update(Options next) {
        draft=next;
        boolean changed=!initial.equals(next);
        submit.setText(changed?"应用并重排":grid?"应用筛选":"再来一轮");
        submit.setEnabled(!grid||changed);
        submit.setAlpha(submit.isEnabled()?1f:.45f);
    }

    private void choices(LinearLayout parent,String title,String[] labels,int selected,boolean locked,
                         IntConsumer picked) {
        var heading=ui.text(title,13,ui.ink,true);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0,ui.dp(13),0,ui.dp(6));
        parent.addView(heading);
        var row=new SearchWrap(ui.a);
        parent.addView(row);
        for(int i=0;i<labels.length;i++){
            var button=new RadioButton(ui.a);
            button.setText(labels[i]);
            ActionStyle.similarFilter(button,i==selected);
            button.setEnabled(!locked||i==selected);
            int option=i;
            button.setOnClickListener(v->{
                if(locked||button.isSelected())return;
                for(int j=0;j<row.getChildCount();j++){
                    var item=(RadioButton)row.getChildAt(j);
                    if(item.isSelected()!=(j==option))ActionStyle.similarFilter(item,j==option);
                }
                picked.accept(option);
            });
            row.addView(button,Ui.lp(-2,-2));
        }
        SearchStyle.radioGroup(row,title);
    }
}
