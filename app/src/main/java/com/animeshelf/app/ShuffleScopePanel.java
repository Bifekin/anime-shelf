package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.ShuffleSession.Options;
import java.util.ArrayList;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Grid and viewer edit a local draft. Only the host can publish a new round. */
final class ShuffleScopePanel {
    static final String UNREADABLE="上次的条件无法读取，请重置或重新选择";

    private final BaseGalleryActivity host;
    private final ShuffleSession session;
    private final long number;
    private final ShuffleOrder order;
    private final BooleanSupplier valid;
    private final Consumer<ShuffleSettings> apply;
    private final Runnable cancel;
    private final SearchStyle ui;
    private final ShuffleSettings original,defaults;
    private final AlertDialog dialog;
    private final LinearLayout fields;
    private final Button submit;
    private final SearchWrap favorites,rating,stacks;
    private final ScopeRow folderRow,albumRow,tagRow,groupRow;
    private final boolean repairing,unreadable;
    private View warning;
    private boolean needsDecision,finished,reading;
    private int picker;
    private AlertDialog child;
    private ShuffleSettings draft;

    ShuffleScopePanel(BaseGalleryActivity host,ShuffleSession session,String invalid,
                      BooleanSupplier valid,Consumer<ShuffleSettings> apply,Runnable cancel){
        this.host=host;
        this.session=session;
        this.valid=valid;
        this.apply=apply;
        this.cancel=cancel;
        number=session.number;
        var round=session.round;
        order=round.order();
        defaults=ShuffleSettings.defaults(round.source());
        original=draft=ShuffleSettings.of(round);
        repairing=needsDecision=!invalid.isEmpty();
        unreadable=UNREADABLE.equals(invalid);
        ui=new SearchStyle(host);

        var root=TagUi.column(host);
        dialog=new GalleryDialogBuilder(host).setView(root).create();
        secure(dialog);
        dialog.setOnDismissListener(d->close());
        var header=ui.row();
        header.setPaddingRelative(ui.side,0,0,0);
        var title=ui.text("范围筛选",17,ui.ink,true);
        title.setAccessibilityHeading(true);
        header.addView(title,Ui.lp(0,-2,1));
        ui.icon(header,"close","关闭",ui.muted,this::close);
        root.addView(header);
        ui.line(root,0);

        var scroll=new ScrollView(host);
        fields=TagUi.column(host);
        fields.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(12));
        scroll.addView(fields);
        root.addView(scroll,Ui.lp(-1,-2,1));

        var entry=ui.text(session.label,14,ui.ink,true);
        entry.setMaxLines(1);
        entry.setEllipsize(TextUtils.TruncateAt.END);
        entry.setOnLongClickListener(v->{
            if(!active())return true;
            boolean expand=entry.getMaxLines()==1;
            entry.setText(expand?session.fullLabel:session.label);
            entry.setMaxLines(expand?Integer.MAX_VALUE:1);
            entry.setEllipsize(expand?null:TextUtils.TruncateAt.END);
            return true;
        });
        entry.setFocusable(true);
        row("来源",0).addView(entry,Ui.lp(0,-2,1));
        if(order!=null){
            var text=Ui.integer(order.memberTotal())+" 张图片  ·  "+Ui.integer(round.size())+" 项";
            row("本轮",5).addView(ui.text(text,13,ui.muted,false),Ui.lp(0,-2,1));
        }
        if(repairing)repairPrompt(invalid);
        var divider=new View(host);
        divider.setBackgroundColor(ui.rule);
        var line=Ui.lp(-1,ui.dp(1));
        line.topMargin=ui.dp(10);
        fields.addView(divider,line);

        var locked=defaults.options();
        favorites=choices("收藏",new String[]{"不限","只看收藏"},locked.favorites()?"收藏夹限定":null,
                i->options(i==1,draft.options().rating(),draft.options().independent()));
        rating=choices("评级",new String[]{"不限","4 星及以上","5 星"},null,
                i->options(draft.options().favorites(),i==0?0:i+3,draft.options().independent()));
        stacks=choices("堆叠",new String[]{"每叠一张","每张独立"},locked.independent()?"单叠限定":null,
                i->options(draft.options().favorites(),draft.options().rating(),i==1));

        var names=round.source().names();
        folderRow=new ScopeRow("folder","文件夹",()->pickTree(true),()->folder(""));
        albumRow=new ScopeRow("album","相册",()->pickTree(false),()->album(0,false,""));
        tagRow=new ScopeRow("tag","标签",this::pickTag,()->tag(0,""));
        groupRow=new ScopeRow("collection","标签组",this::pickGroup,()->group(0,""));
        folderRow.update(folderLabel(draft.scope().folder()));
        albumRow.update(names.album());
        tagRow.update(names.tag());
        groupRow.update(names.group());

        ui.line(root,0);
        var actions=ui.footer();
        actions.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(10));
        ui.footerAction(actions,"重置",false,this::reset);
        ui.footerAction(actions,"取消",false,this::close);
        submit=ui.footerAction(actions,"应用并重排",true,this::submit);
        // A second alpha over the primary button's disabled state obscures its label.
        int[] disabled={-android.R.attr.state_enabled};
        var face=new StateListDrawable();
        face.addState(disabled,ui.shape(ui.tone,4,ui.rule));
        face.addState(new int[0],selectedFace(4));
        submit.setBackground(face);
        submit.setPaddingRelative(ui.dp(10),0,ui.dp(10),0);
        submit.setTextColor(new ColorStateList(new int[][]{disabled,{}},new int[]{ui.muted,ui.onFill}));
        if(host.getResources().getConfiguration().screenWidthDp<=360&&ui.large){
            for(int i=0;i<actions.getChildCount();i++){
                var button=(Button)actions.getChildAt(i);
                button.setTextSize(13);
                button.setPaddingRelative(ui.dp(6),0,ui.dp(6),0);
            }
        }
        root.addView(actions);
        render();
    }

    // A picker with no available rows shows a hint and returns null.
    private static AlertDialog secure(AlertDialog dialog){
        if(dialog!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        return dialog;
    }

    void show(){
        if(finished||dialog.isShowing())return;
        if(!current()){close();return;}
        dialog.show();
        ui.centeredPanel(dialog);
    }

    private boolean current(){
        return !host.isFinishing()&&!host.isDestroyed()&&!host.themeRestarting()&&valid.getAsBoolean()
                &&session.number==number&&session.round.order()==order&&session.current(host);
    }
    private boolean active(){
        if(finished||!dialog.isShowing())return false;
        if(current())return true;
        close();
        return false;
    }

    void close(){finish(false);}
    private void submit(){
        if(active()&&submit.isEnabled())finish(true);
    }
    private void finish(boolean accepted){
        if(finished)return;
        finished=true;
        if(child!=null)child.dismiss();
        dialog.dismiss();
        if(accepted)apply.accept(draft);
        else cancel.run();
    }

    private LinearLayout row(String label,int top){
        var line=ui.row();
        line.setBaselineAligned(false);
        line.setPadding(0,ui.dp(top),0,0);
        var key=ui.text(label,13,ui.muted,true);
        key.setMinWidth(Math.round(key.getPaint().measureText("堆叠"))+ui.dp(ui.narrow?10:14));
        line.addView(key);
        fields.addView(line,Ui.lp(-1,-2));
        return line;
    }

    private void repairPrompt(String message){
        var box=TagUi.column(host);
        var lp=Ui.lp(-1,-2);
        lp.topMargin=ui.dp(8);
        fields.addView(box,lp);
        warning=box;
        var info=ui.text(message,13,ui.ink,true);
        info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(info);
        if(!unreadable){
            var clear=ui.action(box,"清除失效项",()->{
                if(!active())return;
                needsDecision=false;
                render();
            });
            ActionStyle.outline(clear,false);
            ActionStyle.compactSize(clear,0,32);
            var button=Ui.lp(-2,-2);
            button.topMargin=ui.dp(6);
            clear.setLayoutParams(button);
        }
    }

    // Keep the selected fill opaque while the keyboard or the pointer is over the control.
    private RippleDrawable selectedFace(int radius){
        var fill=ui.shape(ui.fill,radius,0);
        fill.setStroke(ui.dp(1),new ColorStateList(new int[][]{{android.R.attr.state_focused},{}},
                new int[]{ui.onFill,ui.fill}));
        return new RippleDrawable(ColorStateList.valueOf(Ui.alpha(ui.onFill,32)),fill,ui.shape(Color.WHITE,radius,0));
    }

    private SearchWrap choices(String title,String[] labels,String lock,IntConsumer picked){
        var group=new SearchWrap(host,Gravity.START,ui.narrow&&ui.large?4:6);
        row(title,10).addView(group,Ui.lp(0,-2,1));
        if(lock!=null){
            var value=ui.text(labels[1],13,ui.ink,true);
            value.setEnabled(false);
            value.setSelected(true);
            value.setMinHeight(ui.dp(30));
            value.setGravity(Gravity.CENTER_VERTICAL);
            group.addView(value,Ui.lp(-2,-2));
            group.addView(ui.text(lock,12,ui.muted,false),Ui.lp(-2,-2));
            return null;
        }
        for(int i=0;i<labels.length;i++){
            var button=new RadioButton(host);
            button.setText(labels[i]);
            ActionStyle.similarFilter(button,false);
            int[] checked={android.R.attr.state_checked};
            var face=new StateListDrawable();
            face.addState(checked,selectedFace(2));
            face.addState(new int[0],button.getBackground());
            button.setBackground(face);
            button.setTextColor(new ColorStateList(new int[][]{checked,{}},new int[]{ui.onFill,ui.ink}));
            int padding=ui.dp(ui.narrow&&ui.large?6:9);
            button.setPaddingRelative(padding,0,padding,0);
            int index=i;
            button.setOnClickListener(v->{
                if(!button.isSelected()&&active())picked.accept(index);
            });
            group.addView(button,Ui.lp(-2,-2));
        }
        SearchStyle.radioGroup(group,title);
        return group;
    }

    private void mark(SearchWrap group,int selected){
        if(group==null)return;
        for(int i=0;i<group.getChildCount();i++){
            RadioButton button=(RadioButton)group.getChildAt(i);
            if(button.isSelected()==(i==selected))continue;
            button.setChecked(i==selected);
            button.setSelected(i==selected);
        }
    }

    private void render(){
        var opts=draft.options();
        mark(favorites,opts.favorites()?1:0);
        mark(rating,opts.rating()==5?2:opts.rating()==4?1:0);
        mark(stacks,opts.independent()?1:0);
        if(warning!=null)warning.setVisibility(needsDecision?View.VISIBLE:View.GONE);
        boolean enabled=!needsDecision&&(repairing||!original.equals(draft));
        submit.setEnabled(enabled);
    }

    private void options(boolean only,int stars,boolean flat){
        draft=new ShuffleSettings(draft.scope(),new Options(only,stars,flat));
        render();
    }

    private void reset(){
        if(!active())return;
        picker++;
        reading=false;
        needsDecision=false;
        draft=defaults;
        folderRow.update("");
        albumRow.update("");
        tagRow.update("");
        groupRow.update("");
        render();
    }

    private static String folderLabel(String key){
        if(key.isEmpty())return "";
        String relative=key.substring(key.indexOf('|')+1).replace('\\','/');
        String leaf=new java.io.File(relative).getName();
        if(leaf.isEmpty())leaf=key.startsWith("primary|")?"内部存储":"存储根目录";
        return leaf+"（含子目录）";
    }
    private void scope(ShuffleScope scope,ScopeRow row,String name){
        draft=new ShuffleSettings(scope,draft.options());
        row.update(name);
        // Replacing a different filter must not silently clear a missing restriction.
        if(unreadable&&!name.isEmpty())needsDecision=false;
        render();
    }
    private void folder(String key){
        var d=draft.scope();
        scope(new ShuffleScope(key,d.album(),d.smart(),d.tag(),d.group()),folderRow,folderLabel(key));
    }
    private void album(long id,boolean smart,String label){
        var d=draft.scope();
        scope(new ShuffleScope(d.folder(),id,smart,d.tag(),d.group()),albumRow,label);
    }
    private void tag(long id,String label){
        var d=draft.scope();
        scope(new ShuffleScope(d.folder(),d.album(),d.smart(),id,d.group()),tagRow,label);
    }
    private void group(long id,String label){
        var d=draft.scope();
        scope(new ShuffleScope(d.folder(),d.album(),d.smart(),d.tag(),id),groupRow,label);
    }

    private final class ScopeRow {
        final LinearLayout line=ui.row(),target=ui.row();
        final TextView text=ui.text("",13,ui.muted,false);
        final android.widget.ImageView icon,arrow;
        final View clear;
        final String label;
        String shown;
        boolean expanded;

        ScopeRow(String glyph,String label,Runnable select,Runnable reset){
            this.label=label;
            var lp=Ui.lp(-1,-2);
            lp.topMargin=ui.dp(glyph.equals("folder")?12:6);
            fields.addView(line,lp);
            target.setMinimumHeight(ui.dp(44));
            target.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(target,Ui.lp(0,-2,1));
            icon=ui.glyph(glyph,ui.muted,17,38);
            target.addView(icon);
            var key=ui.text(label,14,ui.ink,true);
            key.setMinWidth(Math.round(key.getPaint().measureText("文件夹"))+ui.dp(10));
            target.addView(key);
            text.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            text.setSingleLine();
            text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            target.addView(text,Ui.lp(0,-2,1));
            target.setFocusable(true);
            target.setOnClickListener(v->{if(active()&&!reading&&(child==null||!child.isShowing()))select.run();});
            target.setOnLongClickListener(v->{
                if(!active())return true;
                if(this==folderRow&&!draft.scope().folder().isEmpty()){
                    expanded=!expanded;
                    text.setSingleLine(!expanded);
                    text.setEllipsize(expanded?null:TextUtils.TruncateAt.MIDDLE);
                    text.setText(expanded?SmartValues.folderLabel(draft.scope().folder()):shown);
                }else Ui.toast(host,label+" · "+text.getText());
                return true;
            });
            clear=ui.icon(line,"close","清除"+label,ui.muted,16,38,()->{if(active())reset.run();});
            arrow=ui.glyph("left",ui.muted,14,28);
            arrow.setRotation(180);
            target.addView(arrow);
        }

        void update(String value){
            if(value.equals(shown)&&!expanded)return;
            if(expanded){
                expanded=false;
                text.setSingleLine();
                text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            }
            shown=value;
            boolean chosen=!value.isEmpty();
            ui.surface(line,chosen?ui.tint:ui.field,5,chosen?ui.accent:ui.rule);
            icon.setColorFilter(chosen?ui.accent:ui.muted);
            text.setText(chosen?value:"不限");
            text.setTextColor(chosen?ui.accent:ui.muted);
            text.setPaddingRelative(0,ui.dp(7),chosen?0:ui.dp(4),ui.dp(7));
            target.setContentDescription(label+"，"+text.getText());
            arrow.setVisibility(chosen?View.GONE:View.VISIBLE);
            clear.setVisibility(chosen?View.VISIBLE:View.GONE);
        }
    }

    private void pickTree(boolean folders){
        int ticket=++picker;
        load(ticket,()->new ImageSearchScopePicker(AppDatabase.get(host),folders),pickerView->{
            var current=draft.scope().tree(folders);
            child=secure(pickerView.show(host,current,(q,label)->{
                if(ticket!=picker||!active())return;
                if(folders)folder(q.folder);
                else album(q.id,q.mode.equals("smart"),label);
            }));
        });
    }
    private void pickTag(){
        int ticket=++picker;
        child=secure(TagPicker.chooseId(host,draft.scope().tag(),(id,label)->{
            if(ticket==picker&&active())tag(id,label);
        }));
    }
    private void pickGroup(){
        int ticket=++picker;
        load(ticket,()->{
            var choices=new ArrayList<TagUi.Choice>();
            for(var item:new TagGroups(AppDatabase.get(host)).filterGroups())
                choices.add(new TagUi.Choice(item.id,item.name,""));
            return choices;
        },choices->{
            if(choices.isEmpty()){Ui.toast(host,"还没有标签组");return;}
            var chooser=new TagUi.Chooser(host,"选择标签组","包含组内任一正式标签",choices,
                    Set.of(draft.scope().group()),false,null,ids->{
                if(ticket!=picker||!active())return;
                for(var c:choices)if(ids.contains(c.id)){
                    group(c.id,c.name);
                    break;
                }
            },null,null);
            child=secure(chooser.dialog);
            chooser.showCompact(ui);
        });
    }
    private <T> void load(int ticket,java.util.concurrent.Callable<T> task,Consumer<T> use){
        reading=true;
        TaskUi.interactionWorker.execute(()->{
            try{
                T result=task.call();
                host.runOnUiThread(()->{
                    if(ticket!=picker||!active())return;
                    reading=false;
                    use.accept(result);
                });
            }catch(Exception e){
                host.runOnUiThread(()->{
                    if(ticket!=picker||!active())return;
                    reading=false;
                    Ui.toast(host,"无法读取列表，请重试");
                });
            }
        });
    }
}
