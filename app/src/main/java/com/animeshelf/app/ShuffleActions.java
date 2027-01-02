package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.LinearLayout;
import java.util.function.Consumer;

/** Presentation comes from the shared gallery controls. A shuffled view owns a
 * narrower grant than its entry query, including for the home "all" shortcut. */
final class ShuffleActions {
    private final Activity host;
    private final ShuffleSelection selection;
    private final LibraryQuery source;
    private final Runnable done;
    private final LinearLayout bar,top;
    private long menuGeneration;

    ShuffleActions(Activity host,ShuffleSelection selection,LibraryQuery source,Runnable done){
        this.host=host;
        this.selection=selection;
        this.source=source;
        this.done=done;
        bar=SelectionUi.bar(host,selection::ids,()->source,done,this);
        top=SelectionUi.top(host,selection::ids,()->source,false,this);
    }

    LinearLayout bar(){return bar;}
    LinearLayout top(){return top;}
    boolean folded(){return selection.hasFolded();}

    void refresh(){
        boolean enabled=selection.size()>0&&!selection.busy();
        SelectionUi.shuffleScope(top,selection);
        SelectionUi.buttonsEnabled(top,enabled);
        SelectionUi.enabled(bar,enabled,true);
        bar.setAlpha(enabled?1f:.45f);
    }

    private void checked(Consumer<ShuffleGrant> action){
        if(selection.active()&&!selection.busy())selection.checked(batch->{
            if(selection.active()&&batch.current(host))action.accept(new ShuffleGrant(batch));
        });
    }

    void bottom(int action,View anchor){
        switch(action){
            case 0 -> checked(ids->FileActionUi.perform(host,ids,"rename"));
            case 1 -> checked(ids->SelectionActions.metadata(host,ids,false,done));
            case 2 -> selection.tags();
            case 3 -> selection.favorite();
            case 4 -> checked(ids->{
                if(ids.size()!=1)return;
                ids.menuSerial=selection.picked.serial();
                ids.menuGeneration=++menuGeneration;
                SelectionActions.online(host,anchor,ids,source,()->ready(anchor,ids));
            });
            case 5 -> context(anchor);
        }
    }

    void context(View anchor){
        checked(ids->{
            ids.menuSerial=selection.picked.serial();
            ids.menuGeneration=++menuGeneration;
            SelectionActions.shuffle(host,anchor,ids,source,done,this);
        });
    }

    private boolean current(ShuffleGrant ids){
        return bar.isAttachedToWindow()&&selection.active()&&!selection.busy()
                &&ids.menuSerial==selection.picked.serial()&&ids.current(host);
    }
    boolean ready(View anchor,ShuffleGrant ids){
        return anchor.isAttachedToWindow()&&ids.menuGeneration==menuGeneration&&current(ids);
    }
    private boolean consume(ShuffleGrant ids){
        if(ids.menuGeneration!=menuGeneration||!current(ids))return false;
        menuGeneration++;
        return true;
    }
    void album(ShuffleGrant ids){
        if(consume(ids))selection.album();
    }
    void rating(ShuffleGrant ids,int value){
        if(consume(ids))selection.rating(ids.batch(),value);
    }
    void share(){checked(ids->SelectionUi.share(host,ids));}
    void delete(){checked(ids->TrashUi.confirm(host,ids));}
    void play(){
        checked(ids->host.startActivity(ShuffleGrant.attach(new Intent(host,ViewerActivity.class)
                .putExtra("selection","shuffle").putExtra("slideshow",true),ids)));
    }

    private void checkedMenu(ShuffleGrant ids,boolean bookmarks,Consumer<ShuffleGrant> apply){
        if(!consume(ids))return;
        var explicit=bookmarks?selection.picked.explicit():null;
        // Never re-resolve a whole-stack preference or substitute a new representative.
        // A menu can outlive its first inspection; only its frozen IDs may be used.
        TaskUi.loadRead(host,"核对所选图片",()->{
            ids.verify(host);
            if(explicit!=null){
                var narrowed=new java.util.ArrayList<Long>();
                for(long id:explicit)if(ids.batch().items.containsKey(id))narrowed.add(id);
                var result=new ShuffleGrant(ids.batch().narrow(narrowed));
                result.menuSerial=ids.menuSerial;
                result.menuGeneration=ids.menuGeneration;
                return result;
            }
            return ids;
        },valid->{
            if(valid.menuGeneration+1==menuGeneration&&current(valid))apply.accept(valid);
        });
    }

    void online(ShuffleGrant ids,Models.MediaItem image,long epoch){
        if(ids.size()!=1 || !ids.allows(image))return;
        checkedMenu(ids,false,valid->OnlineImageSearch.start(host,image,epoch,null,null,null,
                ()->valid.menuGeneration+1==menuGeneration&&current(valid)));
    }

    void action(ShuffleGrant ids,int action,StackRepository.MemberTarget target){
        checkedMenu(ids,action==PictureBookmarks.MENU,valid->{
            switch(action){
                case PictureBookmarks.MENU -> PictureBookmarks.submit(host,PictureBookmarks.scope(host),valid,null,true,null);
                case 11 -> host.startActivity(new Intent(host,com.animeshelf.app.imagesearch.ImageSearchActivity.class)
                        .putExtra("imageSearchSource",valid.get(0)));
                case 1 -> {
                    if(!folded())FileActionUi.perform(host,valid,"move");
                    else Ui.confirm(host,host.getString(R.string.selection_move_scope),
                            "仅移动已选的 "+valid.size()+" 张图片，范围外成员保持原位置。",()->{
                        if(valid.menuGeneration+1==menuGeneration&&current(valid))FileActionUi.perform(host,valid,"move");
                    });
                }
                case 9 -> host.startActivity(ShuffleGrant.attach(new Intent(host,EditorActivity.class)
                        .putExtra("id",valid.get(0)),valid));
                case 40 -> StackUi.form(host,valid,source,done);
                case 41 -> selection.viewStack(valid.get(0));
                case 42,43 -> stackActions(valid,action==43);
                case 45 -> StackUi.cover(host,valid.stack(valid.get(0)),valid.get(0),source,done,valid);
                case 47 -> StackConvergeDialog.show(host,valid,source,null);
                case 48 -> OriginUi.batch(host,valid,source,done);
                case 50 -> {
                    if(target==null||target.size()==valid.size()+1)Ui.toast(host,ShuffleGrant.incomplete().getMessage());
                    else StackUi.removeMembers(host,valid,source,target,done);
                }
                default -> SelectionActions.direct(host,source,action,valid,done);
            }
        });
    }

    private void stackActions(ShuffleGrant ids,boolean dissolve){
        if(!selection.whole()){
            Ui.toast(host,"请先点顶部堆叠计数，选择范围内成员");
            return;
        }
        long expanded=selection.expandedStack();
        TaskUi.loadRead(host,"核对堆叠范围",()->ids.cards(host,expanded),targets->{
            if(ids.menuGeneration+1!=menuGeneration||!current(ids))return;
            if(dissolve)StackUi.confirmDissolve(host,targets,source,done,ids);
            else StackCoverQuickPicker.show(host,targets.stacks,source,ids);
        });
    }
}
