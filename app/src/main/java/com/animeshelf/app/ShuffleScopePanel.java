package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.ShuffleSession.Options;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final CheckBox children;
    private Map<Long,String> albumNames,tagNames,groupNames;
    private final boolean repairing,unreadable;
    private View warning;
    private boolean needsDecision,finished,reading;
    private int picker;
    private Dialog child;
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
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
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
        rating=ratings();
        stacks=choices("堆叠",new String[]{"每叠一张","每张独立"},locked.independent()?"单叠限定":null,
                i->options(draft.options().favorites(),draft.options().rating(),i==1));

        var names=round.source().names();
        albumNames=names.albums();
        tagNames=names.tags();
        groupNames=names.groups();
        folderRow=new ScopeRow("folder","文件夹",this::pickFolders,()->folders(Set.of(),draft.scope().children()));
        children=new CheckBox(host);
        children.setText("包含子目录");
        styleOption(children,8);
        children.setOnClickListener(v->{
            if(!active()||draft.scope().folders().isEmpty())return;
            folders(draft.scope().folders(),children.isChecked());
        });
        var include=Ui.lp(-2,-2);
        include.gravity=Gravity.END;
        include.topMargin=ui.dp(6);
        fields.addView(children,include);
        albumRow=new ScopeRow("album","相册",this::pickAlbums,()->albums(Map.of(),Map.of()));
        tagRow=new ScopeRow("tag","标签",this::pickTag,()->tags(Map.of()));
        groupRow=new ScopeRow("collection","标签组",this::pickGroup,()->groups(Map.of()));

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
        renderScope();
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
            styleOption(button,ui.narrow&&ui.large?6:9);
            int index=i;
            button.setOnClickListener(v->{
                if(!button.isSelected()&&active())picked.accept(index);
            });
            group.addView(button,Ui.lp(-2,-2));
        }
        SearchStyle.radioGroup(group,title);
        return group;
    }

    private void styleOption(CompoundButton button,int padding){
        ActionStyle.similarFilter(button,false);
        int[] checked={android.R.attr.state_checked};
        var face=new StateListDrawable();
        face.addState(checked,selectedFace(2));
        face.addState(new int[0],button.getBackground());
        button.setBackground(face);
        button.setTextColor(new ColorStateList(new int[][]{checked,{}},new int[]{ui.onFill,ui.ink}));
        button.setPaddingRelative(ui.dp(padding),0,ui.dp(padding),0);
    }

    private SearchWrap ratings(){
        var group=new SearchWrap(host,Gravity.START,4);
        row("评级",10).addView(group,Ui.lp(0,-2,1));
        for(int n=0;n<=5;n++){
            var button=new CheckBox(host);
            button.setText(n==0?"未评级":n+" 星");
            styleOption(button,6);
            int star=n;
            button.setOnClickListener(v->{
                if(!active())return;
                var opts=draft.options();
                options(opts.favorites(),ShuffleRatings.toggle(opts.rating(),star),opts.independent());
            });
            group.addView(button,Ui.lp(-2,-2));
        }
        return group;
    }

    private static void mark(CompoundButton button,boolean selected){
        // CompoundButton toggles itself before calling the listener. A full mask
        // normalizes to zero, so even the last tapped button may need clearing.
        button.setChecked(selected);
        button.setSelected(selected);
    }
    private void mark(SearchWrap group,int selected){
        if(group==null)return;
        for(int i=0;i<group.getChildCount();i++)mark((CompoundButton)group.getChildAt(i),i==selected);
    }

    private void render(){
        var opts=draft.options();
        mark(favorites,opts.favorites()?1:0);
        for(int i=0;i<rating.getChildCount();i++)
            mark((CompoundButton)rating.getChildAt(i),ShuffleRatings.selected(opts.rating(),i));
        mark(stacks,opts.independent()?1:0);
        var d=draft.scope();
        mark(children,d.children());
        children.setVisibility(d.folders().isEmpty()?View.GONE:View.VISIBLE);
        if(warning!=null)warning.setVisibility(needsDecision?View.VISIBLE:View.GONE);
        submit.setEnabled(!needsDecision&&(repairing||!original.sameFilter(draft)));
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
        albumNames=tagNames=groupNames=Map.of();
        renderScope();
    }

    private static String folderLabel(String key){
        String relative=key.substring(key.indexOf('|')+1);
        if(relative.isEmpty())return key.startsWith("primary|")?"内部存储":"存储根目录";
        return relative.substring(relative.lastIndexOf('/')+1);
    }

    private static String first(Map<Long,String> labels){
        return labels.isEmpty()?"":labels.values().iterator().next();
    }

    private void renderScope(){
        var d=draft.scope();
        folderRow.update(d.folders().isEmpty()?"":folderLabel(d.folders().iterator().next()),d.folders().size());
        var album=first(albumNames);
        int cut=album.lastIndexOf(" / ");
        albumRow.update(cut<0?album:album.substring(cut+3),d.albums().size());
        tagRow.update(first(tagNames),d.tags().size());
        groupRow.update(first(groupNames),d.groups().size());
        render();
    }

    private void scope(ShuffleScope scope){
        picker++;
        reading=false;
        draft=new ShuffleSettings(scope,draft.options());
        // Replacing a different filter must not silently clear a missing restriction.
        if(unreadable)needsDecision=scope.empty();
        renderScope();
    }

    private void folders(Set<String> keys,boolean include){
        var d=draft.scope();
        scope(new ShuffleScope(keys,include,d.albums(),d.tags(),d.groups()));
    }

    private void albums(Map<Long,Boolean> ids,Map<Long,String> names){
        var d=draft.scope();
        albumNames=names;
        scope(new ShuffleScope(d.folders(),d.children(),ids,d.tags(),d.groups()));
    }

    private void tags(Map<Long,String> names){
        var d=draft.scope();
        tagNames=names;
        scope(new ShuffleScope(d.folders(),d.children(),d.albums(),names.keySet(),d.groups()));
    }

    private void groups(Map<Long,String> names){
        var d=draft.scope();
        groupNames=names;
        scope(new ShuffleScope(d.folders(),d.children(),d.albums(),d.tags(),names.keySet()));
    }

    private final class ScopeRow {
        final LinearLayout line=ui.row(),target=ui.row();
        final TextView text=ui.text("",13,ui.muted,false);
        final TextView count=ui.text("",12,ui.muted,false);
        final android.widget.ImageView icon,arrow;
        final View clear;
        final String label;
        String shown;
        int total=-1;
        boolean expanded;

        ScopeRow(String glyph,String label,Runnable select,Runnable reset){
            this.label=label;
            var lp=Ui.lp(-1,-2);
            lp.topMargin=ui.dp(glyph.equals("folder")?12:6);
            fields.addView(line,lp);
            target.setMinimumHeight(ui.dp(44));
            target.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(target,Ui.lp(0,-2,1));
            boolean small=ui.narrow||ui.large;
            icon=ui.glyph(glyph,ui.muted,17,small?30:38);
            target.addView(icon);
            var key=ui.text(label,small?13:14,ui.ink,true);
            key.setPaddingRelative(0,0,ui.dp(6),0);
            target.addView(key);
            text.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            text.setSingleLine();
            text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            target.addView(text,Ui.lp(0,-2,1));
            count.setSingleLine();
            count.setPaddingRelative(ui.dp(6),0,0,0);
            target.addView(count,Ui.lp(-2,-2));
            target.setFocusable(true);
            target.setOnClickListener(v->{if(active()&&!reading&&(child==null||!child.isShowing()))select.run();});
            target.setOnLongClickListener(v->{
                if(!active()||total<=0)return true;
                expanded=!expanded;
                text.setSingleLine(!expanded);
                text.setEllipsize(expanded?null:TextUtils.TruncateAt.MIDDLE);
                String detail=shown;
                if(expanded&&this==folderRow)detail=SmartValues.folderLabel(draft.scope().folders().iterator().next());
                if(expanded&&this==albumRow)detail=first(albumNames);
                text.setText(detail);
                count.setVisibility(expanded?View.GONE:View.VISIBLE);
                return true;
            });
            clear=ui.icon(line,"close","清除"+label,ui.muted,16,small?32:38,()->{if(active())reset.run();});
            arrow=ui.glyph("left",ui.muted,14,28);
            arrow.setRotation(180);
            target.addView(arrow);
        }

        void update(String value,int size){
            if(value.equals(shown)&&size==total&&!expanded)return;
            if(expanded){
                expanded=false;
                text.setSingleLine();
                text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            }
            shown=value;
            total=size;
            boolean chosen=size>0;
            ui.surface(line,chosen?ui.tint:ui.field,5,chosen?ui.accent:ui.rule);
            icon.setColorFilter(chosen?ui.accent:ui.muted);
            text.setText(chosen?value:"不限");
            text.setTextColor(chosen?ui.accent:ui.muted);
            text.setPaddingRelative(0,ui.dp(7),chosen?0:ui.dp(4),ui.dp(7));
            String summary=chosen?"已选 "+size+" 项":"";
            count.setText(summary);
            count.setVisibility(chosen?View.VISIBLE:View.GONE);
            target.setContentDescription(label+"，"+text.getText()+(chosen?"，"+summary:""));
            arrow.setVisibility(chosen?View.GONE:View.VISIBLE);
            clear.setVisibility(chosen?View.VISIBLE:View.GONE);
        }
    }

    private void register(Dialog page){
        page.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        child=page;
        // Both pickers own onDismiss. Release their catalogs even if this draft stays open.
        page.getWindow().getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View view){}
            @Override public void onViewDetachedFromWindow(View view){
                view.removeOnAttachStateChangeListener(this);
                if(child==page){
                    child=null;
                    picker++;
                }
            }
        });
    }

    private static Map<String,String> stringIds(Map<Long,String> names){
        Map<String,String> result=new LinkedHashMap<>();
        names.forEach((id,label)->result.put(Long.toString(id),label));
        return result;
    }
    private static Map<Long,String> numericIds(Map<String,String> selected){
        Map<Long,String> result=new LinkedHashMap<>();
        selected.forEach((id,label)->result.put(Long.parseLong(id),label));
        return result;
    }

    private void pickFolders(){
        int ticket=++picker;
        load(ticket,()->ScopeCatalog.load(AppDatabase.get(host),"folder"),roots->{
            var initial=new LinkedHashMap<String,String>();
            for(String key:draft.scope().folders())initial.put(key,folderLabel(key));
            ScopeCatalog.shuffle(host,"选择文件夹",roots,initial,()->ticket==picker&&active(),
                    selected->folders(selected.keySet(),draft.scope().children()),this::register);
        });
    }
    private void pickAlbums(){
        int ticket=++picker;
        var kinds=new HashMap<Long,Boolean>();
        load(ticket,()->ScopeCatalog.albums(AppDatabase.get(host),false,kinds),roots->
                ScopeCatalog.shuffle(host,"选择相册",roots,stringIds(albumNames),()->ticket==picker&&active(),selected->{
                    var names=numericIds(selected);
                    var ids=new LinkedHashMap<Long,Boolean>();
                    for(long id:names.keySet()){
                        Boolean kind=draft.scope().albums().getOrDefault(id,kinds.get(id));
                        if(kind==null){Ui.toast(host,"相册已变化，请重新选择");return;}
                        ids.put(id,kind);
                    }
                    albums(ids,names);
                },this::register));
    }
    private void pickTag(){
        int ticket=++picker;
        load(ticket,()->new QueryTagPicker.Catalog(AppDatabase.get(host)),catalog->
                QueryTagPicker.shuffle(host,catalog,draft.scope().tags(),()->ticket==picker&&active(),
                        this::tags,this::register));
    }
    private void pickGroup(){
        int ticket=++picker;
        load(ticket,()->{
            var choices=new ArrayList<ScopeCatalog.Item>();
            for(var item:new TagGroups(AppDatabase.get(host)).filterGroups())
                choices.add(new ScopeCatalog.Item(Long.toString(item.id),item.name,item.name,"标签组",List.of()));
            return choices;
        },items->ScopeCatalog.shuffle(host,"选择标签组",items,stringIds(groupNames),()->ticket==picker&&active(),
                selected->groups(numericIds(selected)),this::register));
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
