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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.StringJoiner;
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
    private enum Part {
        FOLDER("文件夹","folder"),ALBUM("相册","album"),TAG("标签","tag"),GROUP("标签组","collection"),
        FAVORITE("收藏","heart"),RATING("评级","starOutline"),STACK("堆叠","stack");
        final String title,glyph;
        Part(String title,String glyph){this.title=title;this.glyph=glyph;}
    }

    // Kept by the host only across configuration changes. Never parcel UI state or pending requests.
    record Saved(long number,ShuffleOrder order,String invalid,ShuffleSettings draft,ShuffleScope.Names names,
                 boolean needsDecision,Part open,boolean all,int scrollY,boolean fullSource){
        boolean matches(ShuffleSession session,String error){
            return number==session.number&&order==session.round.order()&&invalid.equals(error);
        }
    }

    private final EnumMap<Part,SearchSection> sections=new EnumMap<>(Part.class);
    private final ScrollView scroll;
    private final TextView entry;
    private final String invalid;
    private Part open;
    private int layoutVersion;
    private LinearLayout body;
    private SearchWrap options;
    private Button clear;
    private CheckBox children;
    private ShuffleChips chips;
    private Map<Long,String> albumNames,tagNames,groupNames;
    private final boolean repairing,unreadable;
    private View warning;
    private boolean needsDecision,finished,reading;
    private volatile int picker;
    private Dialog child;
    private ShuffleSettings draft;

    ShuffleScopePanel(BaseGalleryActivity host,ShuffleSession session,String invalid,
                      BooleanSupplier valid,Consumer<ShuffleSettings> apply,Runnable cancel){
        this.host=host;
        this.session=session;
        this.invalid=invalid;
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
        dialog=new AlertDialog(host){
            @Override public void onBackPressed(){back();}
        };
        dialog.setView(root);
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

        scroll=new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(open==null||finished||b-t>=ob-ot)return;
            var section=sections.get(open);
            int before=section.offset(scroll);
            // A shrinking window must not cover the active controls with the footer.
            // Leave a user who has scrolled deep into the selection at their current offset.
            if(before<0)return;
            int version=layoutVersion;
            section.reveal(scroll,before,()->version==layoutVersion&&active());
        });
        fields=TagUi.column(host);
        fields.setPadding(ui.side,ui.dp(10),ui.side,0);
        scroll.addView(fields);
        root.addView(scroll,Ui.lp(-1,-2,1));

        entry=ui.text(session.label,14,ui.ink,true);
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

        var names=round.source().names();
        albumNames=names.albums();
        tagNames=names.tags();
        groupNames=names.groups();
        for(Part part:Part.values()){
            var section=new SearchSection(ui,fields,part.name(),part.glyph,part.title,()->toggle(part));
            section.bar.setTag("shuffle-header-"+part.title);
            section.bar.setPadding(0,0,0,0);
            sections.put(part,section);
        }
        // The fixed footer supplies the last divider, including while the list scrolls.
        var last=sections.get(Part.STACK).root;
        last.getChildAt(last.getChildCount()-1).setVisibility(View.GONE);
        ui.line(root,0);
        var footer=ui.row();
        footer.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(10));
        var reset=ui.action(footer,"重置",this::reset);
        ActionStyle.outline(reset,false);
        ActionStyle.compactSize(reset,48,36);
        var actions=ui.footer();
        actions.setPaddingRelative(ui.dp(6),0,0,0);
        footer.addView(actions,Ui.lp(0,-2,1));
        var cancelAction=ui.footerAction(actions,"取消",false,this::close);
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
            for(var button:List.of(reset,cancelAction,submit)){
                button.setTextSize(13);
                button.setPaddingRelative(ui.dp(6),0,ui.dp(6),0);
            }
        }
        root.addView(footer);
        refreshAll();
    }

    void show(){show(null);}

    void show(Saved saved){
        if(finished||dialog.isShowing())return;
        if(!current()){close();return;}
        if(saved!=null){
            if(!saved.matches(session,invalid)){close();return;}
            draft=saved.draft();
            albumNames=saved.names().albums();
            tagNames=saved.names().tags();
            groupNames=saved.names().groups();
            needsDecision=saved.needsDecision();
            if(saved.fullSource()){
                entry.setMaxLines(Integer.MAX_VALUE);
                entry.setEllipsize(null);
                entry.setText(session.fullLabel);
            }
            if(saved.open()!=null)expand(saved.open(),saved.all());
            refreshAll();
        }
        dialog.show();
        ui.centeredPanel(dialog);
        if(android.os.Build.VERSION.SDK_INT>=33){
            dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,this::back);
        }
        if(saved!=null){
            int version=layoutVersion;
            scroll.post(()->{
                if(version!=layoutVersion||!active())return;
                scroll.scrollTo(0,saved.scrollY());
            });
        }
    }

    Saved save(){
        if(finished||!dialog.isShowing()||!session.current(host))return null;
        var names=new ShuffleScope.Names(albumNames,tagNames,groupNames);
        return new Saved(number,order,invalid,draft,names,needsDecision,open,
                chips!=null&&chips.showingAll(),scroll.getScrollY(),entry.getMaxLines()!=1);
    }

    private void back(){
        if(!active())return;
        if(child!=null&&child.isShowing())child.cancel();
        else if(open!=null)toggle(open);
        else close();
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
        collapse();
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
                refreshAll();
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
        body.addView(group,Ui.lp(-1,-2));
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
                if(group==options&&!button.isSelected()&&active())picked.accept(index);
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
        body.addView(group,Ui.lp(-1,-2));
        for(int n=0;n<=5;n++){
            var button=new CheckBox(host);
            button.setText(n==0?"未评级":n+" 星");
            styleOption(button,6);
            int star=n;
            button.setOnClickListener(v->{
                if(group!=options||!active())return;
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

    private void refreshAll(){
        for(Part p:Part.values())header(p);
        if(warning!=null)warning.setVisibility(needsDecision?View.VISIBLE:View.GONE);
        submission();
    }

    private void submission(){
        submit.setEnabled(!needsDecision&&(repairing||!original.sameFilter(draft)));
    }

    private static String stars(int mask){
        if(mask==0)return "不限";
        var result=new StringJoiner("、");
        if(ShuffleRatings.selected(mask,0))result.add("未评级");
        var rated=new StringJoiner("、");
        for(int n=1;n<=5;n++)if(ShuffleRatings.selected(mask,n))rated.add(Integer.toString(n));
        if(rated.length()!=0)result.add(rated+" 星");
        return result.toString();
    }

    private int count(Part p){
        var s=draft.scope();
        return switch(p){
            case FOLDER -> s.folders().size();
            case ALBUM -> s.albums().size();
            case TAG -> s.tags().size();
            case GROUP -> s.groups().size();
            default -> 0;
        };
    }

    private String firstName(Part p){
        return switch(p){
            case FOLDER -> folderLabel(draft.scope().folders().iterator().next());
            case ALBUM -> {
                String path=first(albumNames);
                int at=path.lastIndexOf(" / ");
                yield at<0?path:path.substring(at+3);
            }
            case TAG -> first(tagNames);
            case GROUP -> first(groupNames);
            default -> "";
        };
    }

    private boolean flagged(Part p){
        if(!needsDecision||unreadable)return false;
        // Only the category prefix is relevant, e.g. 标签组 must not flag 标签.
        for(String item:invalid.split("已失效",2)[0].split("、")){
            if(item.equals(p.title)||p==Part.ALBUM&&item.equals("智能相册"))return true;
        }
        return false;
    }

    private void header(Part p){
        var o=draft.options();
        boolean bad=flagged(p),chosen;
        String label,small=null,reason=null;
        switch(p){
            case FAVORITE -> {
                chosen=o.favorites();
                label=chosen?"只看收藏":"不限";
                if(defaults.options().favorites())reason="收藏夹限定";
            }
            case STACK -> {
                chosen=o.independent();
                label=chosen?"每张独立":"每叠一张";
                if(defaults.options().independent())reason="单叠限定";
            }
            case RATING -> {
                chosen=o.rating()!=0;
                label=stars(o.rating());
                if(Integer.bitCount(o.rating())>1)small="已选 "+Integer.bitCount(o.rating())+" 档";
            }
            default -> {
                int n=count(p);
                chosen=n>0;
                if(!chosen)label="不限";
                else if(p==open)label="已选 "+n+" 项";
                else{
                    String depth=p!=Part.FOLDER?"":draft.scope().children()?" · 含子目录":" · 仅本层";
                    label=firstName(p)+(n>1?" 等 "+n+" 项":"")+depth;
                    small=n+" 项"+depth;
                }
            }
        }
        if(bad){
            label+=" · 待核对";
            if(small!=null)small+=" · 待核对";
        }else if(reason!=null&&p!=open){
            small=label;
            label+=" · "+reason;
            reason=null;
        }
        sections.get(p).bind(label,small,chosen,open==p,bad,reason);
    }

    private void invalidatePicker(){
        picker++;
        reading=false;
        var old=child;
        child=null;
        if(old!=null)old.dismiss();
    }

    private void collapse(){
        layoutVersion++;
        invalidatePicker();
        if(open==null)return;
        if(chips!=null)chips.dispose();
        sections.get(open).root.removeView(body);
        open=null;
        body=null;
        chips=null;
        clear=null;
        children=null;
        options=null;
    }

    private void toggle(Part next){
        if(!active())return;
        var section=sections.get(next);
        int before=section.offset(scroll);
        Part previous=open;
        collapse();
        if(previous!=null)header(previous);
        if(previous!=next){
            expand(next,false);
            header(next);
        }
        if(!section.bar.isInTouchMode())section.bar.requestFocus();
        int version=layoutVersion;
        section.reveal(scroll,before,()->version==layoutVersion&&active());
    }

    private void expand(Part part,boolean showAll){
        open=part;
        body=TagUi.column(host);
        body.setPaddingRelative(ui.dp(ui.narrow||ui.large?0:26),ui.dp(3),0,ui.dp(9));
        sections.get(part).root.addView(body,1,Ui.lp(-1,-2));
        var locked=defaults.options();
        switch(part){
            case FAVORITE -> options=choices(part.title,new String[]{"不限","只看收藏"},
                    locked.favorites()?"收藏夹限定":null,
                    i->options(i==1,draft.options().rating(),draft.options().independent()));
            case RATING -> options=ratings();
            case STACK -> options=choices(part.title,new String[]{"每叠一张","每张独立"},
                    locked.independent()?"单叠限定":null,
                    i->options(draft.options().favorites(),draft.options().rating(),i==1));
            default -> {
                var actions=new SearchWrap(host,Gravity.START,6);
                body.addView(actions,Ui.lp(-1,-2));
                var select=ui.action(actions,"＋ 选择"+part.title,()->{
                    if(!active()||open!=part||reading||child!=null||actions.getParent()!=body)return;
                    switch(part){
                        case FOLDER -> pickFolders();
                        case ALBUM -> pickAlbums();
                        case TAG -> pickTag();
                        case GROUP -> pickGroup();
                        default -> throw new IllegalStateException();
                    }
                });
                ActionStyle.outline(select,false);
                ActionStyle.compactSize(select,0,32);
                select.setTextSize(13);
                select.setTextColor(ui.accent);
                if(part==Part.FOLDER){
                    children=new CheckBox(host);
                    children.setText("包含子目录");
                    styleOption(children,7);
                    children.setOnClickListener(v->{
                        if(v==children&&active()&&!draft.scope().folders().isEmpty()){
                            folders(draft.scope().folders(),children.isChecked());
                        }
                    });
                    actions.addView(children,Ui.lp(-2,-2));
                }
                clear=ui.action(actions,"清空本项",()->{
                    if(active()&&open==part&&actions.getParent()==body)remove(part,null);
                });
                clear.setTextSize(13);
                clear.setTextColor(ui.muted);
                ActionStyle.compactSize(clear,0,32);
                clear.setPaddingRelative(ui.dp(3),0,ui.dp(3),0);
                selection(showAll);
            }
        }
        markOptions();
    }

    private void markOptions(){
        if(options==null)return;
        var o=draft.options();
        if(open==Part.RATING){
            for(int i=0;i<options.getChildCount();i++)
                mark((CompoundButton)options.getChildAt(i),ShuffleRatings.selected(o.rating(),i));
        }else mark(options,(open==Part.FAVORITE?o.favorites():o.independent())?1:0);
    }

    private void options(boolean only,int stars,boolean flat){
        draft=new ShuffleSettings(draft.scope(),new Options(only,stars,flat));
        markOptions();
        header(open);
        submission();
    }

    private void reset(){
        if(!active())return;
        collapse();
        needsDecision=false;
        draft=defaults;
        albumNames=tagNames=groupNames=Map.of();
        refreshAll();
        scroll.scrollTo(0,0);
    }

    private static String folderLabel(String key){
        String relative=key.substring(key.indexOf('|')+1);
        if(relative.isEmpty())return key.startsWith("primary|")?"内部存储":"存储根目录";
        return relative.substring(relative.lastIndexOf('/')+1);
    }

    private static String first(Map<Long,String> labels){
        return labels.isEmpty()?"":labels.values().iterator().next();
    }

    private Map<String,String> labels(Part part){
        return switch(part){
            case FOLDER -> {
                var folders=new LinkedHashMap<String,String>();
                for(String key:draft.scope().folders())folders.put(key,key);
                yield folders;
            }
            case ALBUM -> stringIds(albumNames);
            case TAG -> stringIds(tagNames);
            case GROUP -> stringIds(groupNames);
            default -> throw new IllegalStateException();
        };
    }

    private void selection(boolean all){
        boolean any=count(open)>0;
        clear.setVisibility(any?View.VISIBLE:View.GONE);
        if(children!=null){
            mark(children,draft.scope().children());
            children.setVisibility(any?View.VISIBLE:View.GONE);
        }
        if(!any){
            if(chips!=null){
                chips.dispose();
                body.removeView(chips);
                chips=null;
            }
            return;
        }
        if(chips!=null){chips.update(labels(open));return;}
        Part p=open;
        int version=layoutVersion;
        chips=new ShuffleChips(ui,p.title,labels(p),all,key->{
            if(version==layoutVersion&&active()&&open==p)remove(p,key);
        });
        var lp=Ui.lp(-1,-2);
        lp.topMargin=ui.dp(7);
        body.addView(chips,lp);
    }

    // A null key clears only the open category. Keys are stable IDs or volume-qualified paths.
    private void remove(Part part,String key){
        var d=draft.scope();
        if(part==Part.FOLDER){
            var keep=new LinkedHashSet<>(d.folders());
            if(key==null)keep.clear();else keep.remove(key);
            folders(keep,d.children());
        }else if(part==Part.ALBUM){
            var keep=new LinkedHashMap<>(d.albums());
            if(key==null)keep.clear();else keep.remove(Long.valueOf(key));
            var names=new LinkedHashMap<>(albumNames);
            names.keySet().retainAll(keep.keySet());
            albums(keep,names);
        }else{
            var keep=new LinkedHashMap<>(part==Part.TAG?tagNames:groupNames);
            if(key==null)keep.clear();else keep.remove(Long.valueOf(key));
            if(part==Part.TAG)tags(keep);else groups(keep);
        }
    }

    private void scope(ShuffleScope scope){
        picker++;
        reading=false;
        boolean depthOnly=open==Part.FOLDER&&draft.scope().folders().equals(scope.folders());
        draft=new ShuffleSettings(scope,draft.options());
        if(unreadable){
            needsDecision=scope.empty();
            warning.setVisibility(needsDecision?View.VISIBLE:View.GONE);
        }
        if(depthOnly)mark(children,scope.children());else selection(false);
        header(open);
        submission();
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
            if(ticket!=picker)return;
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
