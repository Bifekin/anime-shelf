package com.animeshelf.app;

import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.animeshelf.app.ShuffleSession.Options;
import java.util.*;
import java.util.function.Consumer;

/** Draft-only range editor. The grid owns the single publication point for a new draw. */
final class ShuffleScopePanel {
    private final ShuffleGridActivity host;
    private final SearchStyle ui;
    private final ShuffleSettings original;
    private final boolean home,locked,invalid;
    private final AlertDialog dialog;
    private AlertDialog child;
    private final LinearLayout fields;
    private final Button submit;
    private boolean favorites,reading;
    private String folder,folderName,albumName,tagName,groupName;
    private long album,tag,group;
    private boolean smart;

    ShuffleScopePanel(ShuffleGridActivity host,boolean home,boolean invalid){
        this.host=host;
        this.home=home;
        this.invalid=invalid;
        ui=new SearchStyle(host);
        var session=host.session;
        var source=session.round.source();
        original=ShuffleSettings.of(session.round);
        locked=source.favoritesOnly();
        favorites=original.options().favorites();
        var scope=original.scope();
        folder=scope.folder();
        album=scope.album();
        smart=scope.smart();
        tag=scope.tag();
        group=scope.group();
        var names=source.names();
        folderName=names.folder();
        albumName=names.album();
        tagName=names.tag();
        groupName=names.group();

        var root=TagUi.column(host);
        dialog=new GalleryDialogBuilder(host).setView(root).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var header=ui.row();
        header.setPaddingRelative(ui.side,0,0,0);
        var title=ui.text("浏览范围",17,ui.ink,true);
        title.setAccessibilityHeading(true);
        header.addView(title,Ui.lp(0,-2,1));
        ui.icon(header,"close","关闭",ui.muted,this::close);
        root.addView(header);
        ui.line(root,0);

        var scroll=new ScrollView(host);
        var body=TagUi.column(host);
        body.setPadding(ui.side,ui.dp(12),ui.side,ui.dp(12));
        scroll.addView(body);
        root.addView(scroll,Ui.lp(-1,-2,1));
        var entry=ui.text("起点  ·  "+(home?"全部媒体":session.label),14,ui.ink,true);
        entry.setTextIsSelectable(false);
        body.addView(entry);
        var caption=ui.text("只看同时符合条件的图片。各入口分别记忆。",12,ui.muted,false);
        caption.setPadding(0,ui.dp(5),0,ui.dp(8));
        body.addView(caption);
        fields=TagUi.column(host);
        body.addView(fields);
        if(original.options().rating()>0){
            var rating=ui.text("另有评分限制  ·  "+original.options().rating()+" 星及以上，可在筛选中调整",12,ui.muted,false);
            rating.setPadding(0,ui.dp(8),0,0);
            body.addView(rating);
        }
        ui.line(root,0);
        var actions=ui.footer();
        actions.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(10));
        ui.footerAction(actions,"重置",false,this::reset);
        ui.footerAction(actions,"取消",false,this::close);
        submit=ui.footerAction(actions,"应用并重排",true,()->{
            if(!active())return;
            var next=draft();
            close();
            host.applyRange(next);
        });
        root.addView(actions);
        render();
    }

    void show(){dialog.show();ui.centeredPanel(dialog);}
    void close(){
        dialog.dismiss();
        if(child!=null)child.dismiss();
    }
    private boolean active(){return dialog.isShowing()&&host.canSeek()&&host.session.current(host);}

    private ShuffleSettings draft(){
        var opts=original.options();
        return new ShuffleSettings(new ShuffleScope(folder,album,smart,tag,group),
                new Options(favorites,opts.rating(),opts.independent()));
    }
    private void reset(){
        favorites=locked;
        folder=folderName=albumName=tagName=groupName="";
        album=tag=group=0;
        smart=false;
        render();
    }

    private void render(){
        fields.removeAllViews();
        var modes=new SearchWrap(host);
        modes.setPadding(0,0,0,ui.dp(5));
        fields.addView(modes);
        if(!locked)mode(modes,home?"全部媒体":"原范围",false);
        mode(modes,locked?"仅收藏夹":"只看收藏",true);
        row("folder","文件夹",folderName.isEmpty()?"":folderName+"（含子目录）",
                ()->pickTree(true),()->folder=folderName="");
        row("album","相册",albumName,()->pickTree(false),()->{album=0;smart=false;albumName="";});
        row("tag","标签",tagName,this::pickTag,()->{tag=0;tagName="";});
        row("collection","标签组",groupName,this::pickGroup,()->{group=0;groupName="";});
        submit.setEnabled(invalid||!original.equals(draft()));
        submit.setAlpha(submit.isEnabled()?1f:.45f);
    }
    private void mode(SearchWrap parent,String title,boolean value){
        var chip=ui.action(parent,title,()->{favorites=value;render();});
        ui.tool(chip,value?"heart":"photos",value==favorites);
        chip.setSelected(value==favorites);
        if(locked)chip.setClickable(false);
    }

    private void row(String glyph,String label,String value,Runnable select,Runnable clear){
        boolean chosen=!value.isEmpty();
        var line=ui.row();
        var lp=Ui.lp(-1,-2);
        lp.topMargin=ui.dp(6);
        fields.addView(line,lp);
        ui.surface(line,chosen?ui.tint:ui.field,5,chosen?ui.accent:ui.rule);
        var target=ui.row();
        target.setMinimumHeight(ui.dp(44));
        target.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(target,Ui.lp(0,-2,1));
        target.addView(ui.glyph(glyph,chosen?ui.accent:ui.muted,17,38));
        var key=ui.text(label,14,ui.ink,true);
        key.setMinWidth(Math.round(key.getPaint().measureText("文件夹"))+ui.dp(10));
        target.addView(key);
        var text=ui.text(chosen?value:"不限",13,chosen?ui.accent:ui.muted,false);
        text.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        text.setPaddingRelative(0,ui.dp(7),chosen?0:ui.dp(4),ui.dp(7));
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        target.addView(text,Ui.lp(0,-2,1));
        target.setContentDescription(label+"，"+text.getText());
        target.setFocusable(true);
        target.setOnClickListener(v->{if(active()&&!reading)select.run();});
        target.setOnLongClickListener(v->{Ui.toast(host,label+" · "+text.getText());return true;});
        if(chosen)ui.icon(line,"close","清除"+label,ui.muted,16,38,()->{clear.run();render();});
        else {
            var arrow=ui.glyph("left",ui.muted,14,28);
            arrow.setRotation(180);
            target.addView(arrow);
        }
    }

    private void pickTree(boolean folders){
        load(()->new ImageSearchScopePicker(AppDatabase.get(host),folders),picker->{
            var current=draft().scope().tree(folders);
            child=picker.show(host,current,(q,label)->{
                if(!active())return;
                if(folders){folder=q.folder;folderName=SmartValues.folderLabel(folder);}
                else{album=q.id;smart=q.mode.equals("smart");albumName=label;}
                render();
            });
        });
    }
    private void pickTag(){
        child=TagPicker.chooseId(host,tag,(id,label)->{
            if(!active())return;
            tag=id;tagName=label;render();
        });
    }
    private void pickGroup(){
        load(()->{
            var choices=new ArrayList<TagUi.Choice>();
            for(var item:new TagGroups(AppDatabase.get(host)).filterGroups())
                choices.add(new TagUi.Choice(item.id,item.name,""));
            return choices;
        },choices->{
            if(choices.isEmpty()){Ui.toast(host,"还没有标签组");return;}
            var chooser=new TagUi.Chooser(host,"选择标签组","包含组内任一正式标签",choices,
                    Set.of(group),false,null,ids->{
                if(!active())return;
                for(var c:choices)if(ids.contains(c.id)){
                    group=c.id;groupName=c.name;render();break;
                }
            },null,null);
            child=chooser.dialog;
            chooser.showCompact(ui);
        });
    }
    private <T> void load(java.util.concurrent.Callable<T> task,Consumer<T> use){
        reading=true;
        TaskUi.interactionWorker.execute(()->{
            try{
                T result=task.call();
                host.runOnUiThread(()->{reading=false;if(active())use.accept(result);});
            }catch(Exception e){
                host.runOnUiThread(()->{reading=false;if(active())Ui.toast(host,"无法读取列表，请重试");});
            }
        });
    }
}
