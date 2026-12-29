package com.animeshelf.app;

import android.app.*;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleGridWindow.Anchor;
import com.animeshelf.app.rename.BatchRenameActivity;
import com.animeshelf.app.ShuffleGridWindow.Expansion;
import com.animeshelf.app.ShuffleSession.Options;
import com.animeshelf.app.ShuffleSession.Round;
import java.util.*;
import java.util.concurrent.ExecutorService;

/** One viewport, owned by the current host. State survives a tab switch without retaining views. */
final class ShuffleGridController {
    private final Handler main=new Handler(Looper.getMainLooper());
    static final class State {
        final String token=UUID.randomUUID().toString();
        final boolean home;
        boolean invalidSettings;
        String repairMessage="";
        ShuffleScopePanel.Saved restorePanel;
        final ShuffleSession session;
        final ShuffleSelection selection=new ShuffleSelection();
        Anchor anchor=Anchor.TOP,parent=Anchor.TOP,masonryTap=Anchor.TOP;
        Expansion expansion=Expansion.NONE;
        long launchedRound;
        int lastVisible;
        boolean retry,partial,damaged,reconcile;
        static State home(MainActivity a){
            return new State(new ShuffleSession(a,new LibraryQuery(),"全部媒体"),true);
        }
        State(ShuffleSession session,boolean home){this.session=session;this.home=home;}
    }
    final BaseGalleryActivity activity;
    final State state;
    final ShuffleSession session;
    final ShuffleGridPager pager;
    final ShuffleSelection selection;
    private final MainActivity home;
    private final TextView nav;
    private final LinearLayout top;
    private final Button adjust;
    private final ExecutorService worker=TaskUi.serial("ShuffleGrid");
    private final TextView title,more,hint;
    private final ImageButton mix;
    private LinearLayout empty,selectionHost;
    private ProgressBar progress;
    private ShuffleScopePanel scopePanel;
    private ShuffleScopePanel.Saved pausedPanel;
    private AlertDialog dialog;
    private CancellationSignal work;
    private boolean active,blocking,opening;
    private final Runnable showWait=()->{if(active&&blocking)progress.setVisibility(View.VISIBLE);};
    private enum Request { DRAW, RETURN, SLIDE, SEEK, EXPAND, RETRY }
    private PopupMenu popup;
    private boolean detached;
    private final Runnable savePosition=this::remember;

    ShuffleGridController(BaseGalleryActivity a,State state,FrameLayout body){
        this.activity=a;
        this.state=state;
        home=state.home?(MainActivity)a:null;
        session=state.session;
        selection=state.selection;
        pager=new ShuffleGridPager(this,body.findViewById(R.id.grid));
        title=a.findViewById(R.id.title);
        title.setAccessibilityHeading(true);
        MarqueeTitleUi.disable(title);
        if(home==null)a.findViewById(R.id.titleCount).setVisibility(View.GONE);
        nav=a.findViewById(state.home?R.id.btnNavigation:R.id.btnBack);
        if(home==null)nav.setOnClickListener(v->a.onBackPressed());
        mix=a.findViewById(R.id.btnSearch);
        var sort=a.findViewById(R.id.btnSort);
        sort.setVisibility(View.GONE);
        sort.setContentDescription(null);
        sort.setTooltipText(null);
        sort.setOnClickListener(null);
        sort.setClickable(false);
        sort.setFocusable(false);
        sort.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tool(mix,"shuffle","重新随机",()->draw(session.round.options()));
        more=a.findViewById(state.home?R.id.topBadge:R.id.btnSelect);
        Ui.setVectorIcon(more,R.drawable.ic_nav_more);
        more.setTooltipText("更多操作");
        if(home==null)more.setOnClickListener(v->menu());
        var placeholder=body.findViewById(R.id.selectionBar);
        if(placeholder!=null)body.removeView(placeholder);
        selectionHost=selection.bar(this);
        selectionHost.setId(R.id.selectionBar);
        selectionHost.setVisibility(View.GONE);
        var bar=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        int margin=Ui.dp(a,12);
        bar.setMargins(margin,0,margin,margin);
        body.addView(selectionHost,bar);
        top=selection.top();
        ((ViewGroup)nav.getParent()).addView(top);
        empty=body.findViewById(R.id.empty);
        hint=body.findViewById(R.id.emptyHint);
        for(int i=0;i<empty.getChildCount();i++)Ui.themeText((TextView)empty.getChildAt(i),Color.TRANSPARENT);
        adjust=Ui.button(a,"重新随机");
        ActionStyle.outline(adjust,false);
        adjust.setVisibility(View.GONE);
        adjust.setOnClickListener(v->{if(state.damaged)applyRange(ShuffleSettings.of(session.round));});
        var space=Ui.lp(-2,-2);
        space.topMargin=Ui.dp(a,12);
        empty.addView(adjust,space);
        progress=new ProgressBar(a);
        progress.setVisibility(View.GONE);
        progress.setContentDescription("正在准备随机浏览");
        int side=Ui.dp(a,36);
        body.addView(progress,new FrameLayout.LayoutParams(side,side,Gravity.CENTER));
        chrome();
    }

    LibraryQuery sourceQuery(){return session.round.source().entryQuery();}
    boolean selecting(){return !selection.picked.isEmpty();}
    boolean shortcut(int code,KeyEvent event){
        if(event.hasModifiers(KeyEvent.META_CTRL_ON)&&code==KeyEvent.KEYCODE_A&&selecting()&&interactive()){
            selection.toggleAll();
            return true;
        }
        return false;
    }

    private void tool(ImageButton button,String glyph,String label,Runnable run){
        button.setImageDrawable(new ToolbarIcons.Icon(glyph,Color.WHITE));
        button.setContentDescription(label);
        button.setTooltipText(label);
        ActionStyle.icon(button);
        button.setOnClickListener(v->{if(canSeek())run.run();});
    }
    private void chrome(){
        boolean scoped=child();
        boolean selecting=selecting();
        title.setLongClickable(false);
        title.setFocusable(selecting);
        if(selecting){
            title.setOnClickListener(v->{if(selecting()&&interactive())selection.toggleAll();});
            selection.count(title);
        }else{
            title.setOnClickListener(null);
            title.setClickable(false);
            title.setContentDescription(null);
            title.setText(R.string.shuffle_browse);
        }
        int icon=selecting?R.drawable.ic_nav_close:home==null||scoped?R.drawable.ic_nav_back:R.drawable.ic_nav_menu;
        Ui.setVectorIcon(nav,icon);
        nav.setContentDescription(selecting?"取消选择":home==null||scoped?"返回":"分类导航");
        nav.setTooltipText(nav.getContentDescription());
        boolean hide=selecting||scoped||state.invalidSettings||state.damaged;
        mix.setVisibility(hide?View.GONE:View.VISIBLE);
        top.setVisibility(selecting?View.VISIBLE:View.GONE);
        more.setVisibility(selecting?View.GONE:View.VISIBLE);
        if(selecting!=(selectionHost.getVisibility()==View.VISIBLE)){
            selectionHost.setVisibility(selecting?View.VISIBLE:View.GONE);
            pager.insets(selecting);
            if(home!=null)home.shuffleSelectionChanged(selecting);
        }
        selection.refresh();
        if(activity.pageArt!=null)activity.pageArt.refreshControls();
    }

    private boolean canEditRange(){
        return canSeek()&&!pager.seeking&&!selecting()&&!child()&&session.current(activity);
    }

    State retained(){
        state.restorePanel=pausedPanel;
        return state;
    }

    private void reopenPanel(){
        var saved=state.restorePanel;
        state.restorePanel=null;
        if(saved!=null&&saved.matches(session,state.repairMessage))ranges(saved);
    }

    private void ranges(){ranges(null);}
    private void ranges(ShuffleScopePanel.Saved saved){
        if(scopePanel!=null||!canEditRange())return;
        scopePanel=new ShuffleScopePanel(activity,session,state.repairMessage,this::canEditRange,
                next->{scopePanel=null;applyRange(next);},()->scopePanel=null);
        scopePanel.show(saved);
    }

    void applyRange(ShuffleSettings next){
        if(!canEditRange()||scopePanel!=null)return;
        if(!state.invalidSettings&&!state.damaged&&next.sameFilter(ShuffleSettings.of(session.round)))return;
        load(Request.DRAW,Anchor.TOP,Expansion.NONE,next.options(),next.scope());
    }

    void menu(){
        if(!canSeek()||selecting()||scopePanel!=null)return;
        popup=new PopupMenu(activity,more);
        var items=popup.getMenu();
        final long number=session.number;
        if(!child())
            items.add("范围筛选").setOnMenuItemClickListener(i->{
                if(number==session.number)ranges();
                return true;
            });
        items.add("更改视图").setOnMenuItemClickListener(i->{
            DisplayOptions.views(activity,pager.grid,()->{if(active)pager.refresh(false);});return true;
        });
        if(state.expansion.stack()!=0&&!state.expansion.child())
            items.add("收起堆叠").setOnMenuItemClickListener(i->{collapse();return true;});
        if(state.partial)items.add("重试不可读图片").setOnMenuItemClickListener(i->{retry();return true;});
        popup.show();
    }

    void resume(){
        if(active||detached||activity.isFinishing()||activity.themeRestarting())return;
        active=true;
        pausedPanel=null;
        opening=false;
        if(!session.current(activity)){expire();return;}
        selection.attach(this);
        if(state.retry){showRetry();return;}
        if(state.damaged){damaged();reopenPanel();return;}
        if(state.invalidSettings){invalidSettings();reopenPanel();return;}
        if(session.round.order()==null){draw(session.round.options());return;}
        var r=session.round;
        pager.refresh(!selection.picked.isEmpty());
        if(session.viewed>=0 && session.viewed<r.size()){
            boolean replaced=state.launchedRound!=session.number;
            boolean fromChild=state.expansion.child();
            if(replaced||state.expansion.stack()!=r.order().stack(session.viewed))state.expansion=Expansion.NONE;
            var layout=new ShuffleGridWindow.Layout(r.order(),state.expansion);
            long target=r.order().independent()&&!state.expansion.child()?r.order().representative(session.viewed):session.viewedMember;
            int pos=layout.locate(target);
            if(pager.grid.isMasonry()&&pos>=0){
                // Visible extrema can enclose a fully offscreen tile in another column.
                long id=layout.id(pos);
                int y=!replaced&&id==state.masonryTap.member()?state.masonryTap.offset():pager.grid.getHeight()/4;
                state.anchor=new Anchor(id,pos,y);
            }else if(replaced||fromChild&&!state.expansion.child()||pos<state.anchor.resolve(layout)||pos>state.lastVisible)
                state.anchor=new Anchor(target,Math.max(0,pos),pager.grid.getHeight()/4);
            session.viewed=-1;
        }
        state.masonryTap=Anchor.TOP;
        load(Request.RETURN,state.anchor,state.expansion,null);
    }
    void pause(){
        if(!active)return;
        active=false;
        main.removeCallbacks(savePosition);
        if(popup!=null){popup.dismiss();popup=null;}
        // Only onRetainNonConfigurationInstance transfers a draft to the next host.
        pausedPanel=scopePanel==null?null:scopePanel.save();
        if(scopePanel!=null){scopePanel.close();scopePanel=null;}
        remember();
        cancel();
        selection.detach(this);
        pager.clear();
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    void detach(){
        if(detached)return;
        pause();
        detached=true;
        cancel();
        worker.shutdownNow();
        if(top.getParent() instanceof ViewGroup parent)parent.removeView(top);
        title.setOnClickListener(null);
        title.setClickable(false);
        title.setFocusable(View.FOCUSABLE_AUTO);
        title.setContentDescription(null);
        if(home!=null){
            // MainActivity rebinds the ordinary sort icon, label and action.
            var sort=home.findViewById(R.id.btnSort);
            sort.setFocusable(View.FOCUSABLE_AUTO);
            sort.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
    }
    void checkPrivacy(){
        if(!detached&&!session.current(activity))expire();
    }
    private void finish(){
        if(home==null)activity.finish();
        else home.leaveShuffle(this);
    }
    private void expire(){
        if(detached||activity.isFinishing())return;
        pausedPanel=state.restorePanel=null;
        if(scopePanel!=null)scopePanel.close();
        cancel();
        pager.clear();
        selection.picked.clear();
        if(home!=null){
            // Retire private frames immediately. A new session is created after unlock.
            pause();
            title.setText("随机浏览");
            empty.setVisibility(View.GONE);
            top.setVisibility(View.GONE);
            selectionHost.setVisibility(View.GONE);
            if(!com.animeshelf.app.security.AppLockManager.needsUnlock(activity))
                main.post(()->home.restartShuffle(this));
            return;
        }
        Ui.toast(activity,"浏览范围或访问权限已变化，请重新进入");
        finish();
    }
    void reloadAll(){
        state.reconcile=true;
        reload();
    }
    void reload(){
        if(!active||opening||state.invalidSettings||state.damaged||state.retry||activity.isFinishing())return;
        if(!session.current(activity)){expire();return;}
        if(session.round.order()==null){
            if(work==null)draw(session.round.options());
            return;
        }
        remember();
        if(!blocking)load(Request.RETURN,state.anchor,state.expansion,null);
    }
    void settled(){
        if(!active||opening)return;
        main.removeCallbacks(savePosition);
        main.postDelayed(savePosition,220L);
    }
    private void remember(){
        if(pager.page!=null&&!pager.page.rows.isEmpty()&&pager.page.round==session.round){
            if(pager.grid.firstMediaPosition()>=0&&!pager.grid.hasPendingAdapterUpdates()&&!pager.grid.hasPendingPosition()){
                state.anchor=pager.anchor();
                state.lastVisible=pager.lastVisible();
            }
            if(session.current(activity))session.remember(state.anchor,state.expansion,state.parent);
        }
    }
    boolean back(){
        if(blocking){cancel();if(pager.page==null)finish();return true;}
        if(selecting()){clearSelection();return true;}
        if(state.expansion.stack()!=0){collapse();return true;}
        return false;
    }
    boolean child(){return state.expansion.child();}
    private void collapse(){
        var back=state.expansion.child()?state.parent:pager.anchor();
        load(Request.EXPAND,back,Expansion.NONE,null);
    }

    boolean canSeek(){
        return active&&!blocking&&!opening&&!state.retry&&!selection.busy()&&!activity.isFinishing();
    }
    boolean interactive(){return canSeek()&&!pager.seeking&&pager.page!=null;}
    boolean loading(){return work!=null;}
    void slide(Anchor anchor){load(Request.SLIDE,anchor,state.expansion,null);}
    void seek(Anchor anchor){load(Request.SEEK,anchor,state.expansion,null);}
    void cancelSeek(){if(pager.seeking)cancel();}
    // A grid-only redraw can avoid the visible card without calling it a viewed image.
    private ShuffleHistory.Recent recentForDraw(){
        var recent=ShuffleHistory.snapshot();
        if(session.viewedMember!=0 || pager.page==null || pager.page.rows.isEmpty())return recent;
        long id=pager.anchor().member();
        var order=session.round.order();
        int at=order.position(id);
        if(at<0)return recent;
        int n=Math.min(63,recent.ids().length);
        long[] ids=new long[n+1],stacks=new long[n+1];
        ids[0]=id;
        stacks[0]=order.stack(at);
        System.arraycopy(recent.ids(),0,ids,1,n);
        System.arraycopy(recent.stacks(),0,stacks,1,n);
        return new ShuffleHistory.Recent(ids,stacks);
    }

    void draw(Options options){
        if(child()||scopePanel!=null||state.damaged||state.invalidSettings||!canSeek()||!selection.picked.isEmpty())return;
        var source=session.round.source();
        load(Request.DRAW,Anchor.TOP,Expansion.NONE,new Options(options.favorites()||source.favoritesOnly(),
                options.rating(),options.independent()||source.stackOnly()));
    }
    void toggleStack(MediaItem cover){
        if(!interactive()||!selection.picked.isEmpty())return;
        int at=session.round.order().position(cover.id);
        if(at<0||session.round.order().gridId(at)!=cover.id||cover.stackVisibleCount<2)return;
        if(state.expansion.stack()==cover.stackId){collapse();return;}
        boolean large=cover.stackVisibleCount>ShuffleGridWindow.INLINE;
        state.parent=pager.anchor();
        int index=pager.page.local(pager.page.layout.locate(cover.id));
        load(Request.EXPAND,large?Anchor.TOP:pager.tileAnchor(index),
                new Expansion(cover.stackId,cover.id,large),null);
    }
    void tap(int local,boolean longPress){
        if(!interactive()||local<0||local>=pager.adapter.getCount())return;
        if(!session.current(activity)){expire();return;}
        var image=pager.adapter.getItem(local);
        if(longPress||!selection.picked.isEmpty()){
            selection.toggle(image);
            mirrorSelection();
            return;
        }
        int at=session.round.order().position(image.id);
        if(at<0)return;
        remember();
        state.masonryTap=pager.grid.isMasonry()?pager.tileAnchor(local):Anchor.TOP;
        state.launchedRound=session.number;
        session.viewed=-1;
        session.child=child();
        opening=true;
        cancel();
        ShuffleViewer.open(activity,session,at,image.id);
    }
    void clearSelection(){
        selection.picked.clear();
        mirrorSelection();
    }
    void mirrorSelection(){
        if(detached)return;
        var adapter=pager.adapter;
        var selected=adapter.getSelected();
        selected.clear();
        if(!selection.picked.isEmpty())for(var row:adapter.getItems()){
            if(selection.picked.containsKey(row.id))selected.add(row.id);
        }
        adapter.setSelectionMode(!selection.picked.isEmpty());
        chrome();
    }
    void openStack(long member){
        if(!active||pager.page==null||!session.current(activity))return;
        var order=session.round.order();
        int at=order.position(member);
        if(at<0||order.stack(at)==0||order.memberCount(at)<2){
            Ui.toast(activity,"本轮没有其他可查看的版本");
            return;
        }
        clearSelection();
        state.parent=pager.anchor();
        load(Request.EXPAND,new Anchor(member,0,0),new Expansion(order.stack(at),member,true),null);
    }
    void submitted(Set<Long> ids){
        if(!selecting()||detached)return;
        selection.removeSubmitted(ids);
        mirrorSelection();
    }
    void result(int request,int result){
        if(result!=Activity.RESULT_OK||!selecting())return;
        if(request==TagEditorActivity.REQUEST||request==BatchRenameActivity.REQUEST){
            clearSelection();
            reloadAll();
        }
    }

    private void cancel(){
        var signal=work;
        work=null;
        if(signal!=null)TaskUi.worker.execute(signal::cancel);
        main.removeCallbacks(showWait);
        blocking=false;
        if(pager!=null&&pager.seeking){
            pager.seeking=false;
            pager.grid.endFastScroll();
        }
        if(progress!=null)progress.setVisibility(View.GONE);
    }
    private void load(Request request,Anchor anchor,Expansion expansion,Options options){
        load(request,anchor,expansion,options,null);
    }
    private void load(Request request,Anchor anchor,Expansion expansion,Options options,ShuffleScope scope){
        if(!active||activity.isFinishing())return;
        if(!session.current(activity)){expire();return;}
        cancel();
        var signal=new CancellationSignal();
        work=signal;
        boolean slide=request==Request.SLIDE;
        boolean draw=request==Request.DRAW;
        boolean masonry=pager.grid.isMasonry();
        pager.seeking=request==Request.SEEK;
        blocking=!slide&&!pager.seeking;
        if(blocking)main.postDelayed(showWait,200);
        var before=session.round;
        var recent=draw?recentForDraw():null;
        boolean restore=draw&&scope==null&&before.order()==null;
        int columns=pager.windowAlignment();
        int capacity=slide?pager.slideCapacity():pager.screen()*2;
        var overlap=slide?pager.page:null;
        var dirty=draw?Set.<Long>of():Set.copyOf(session.dirty);
        boolean reconcile=!draw&&state.reconcile;
        Anchor parent=state.parent;
        Runnable load=()->{
            try{
                signal.throwIfCanceled();
                Round r=before;
                ShuffleSettings.Resume saved=null;
                if(draw){
                    if(session.settings==null)
                        session.settings=new ShuffleSettings.Store(AppDatabase.get(activity),before.source(),state.home);
                    if(restore){
                        saved=session.settings.restore(before,signal);
                        r=saved.round();
                    }else{
                        var reader=before.source().scoped(scope==null?before.source().limits:scope);
                        r=new Round(reader,null,options);
                    }
                    if(r.order()==null)r=r.draw(r.options(),recent,signal);
                }else if(reconcile){
                    var layout=new ShuffleGridWindow.Layout(r.order(),expansion);
                    r=r.intersect(layout.size==0?0:layout.outer(anchor.resolve(layout)),signal);
                }
                var origin=saved==null?anchor:saved.anchor();
                var child=saved==null?expansion:saved.expansion();
                var parentAnchor=saved==null?parent:saved.parent();
                var page=ShuffleGridWindow.read(r,child,origin,columns,capacity,overlap,dirty,signal);
                // A deleted extra filter may look like a legitimate empty window.
                // Resolve names only on this exceptional path, not on every page.
                boolean oldEmpty=page.round.size()==0&&(!draw||restore)&&r.order()!=null;
                boolean otherMatches=oldEmpty && r.source().fork().read(r.options().favorites(),
                        r.options().rating(),signal).ids().length!=0;
                main.post(()->{
                    if(!accept(signal))return;
                    if(draw&&!restore&&page.round.size()==0&&
                            (before.order()!=null||scope!=null)){
                        Ui.toast(activity,before.size()>0?"此范围没有符合条件的图片，已保留原顺序":"此范围没有符合条件的图片，未应用");
                        return;
                    }
                    if(draw&&!restore&&page.missing&&page.rows.isEmpty()){
                        Ui.toast(activity,"暂时无法读取新一轮，未更改范围");
                        return;
                    }
                    Anchor to=slide?pager.anchor():origin;
                    if(slide && (overlap!=pager.page || masonry!=pager.grid.isMasonry() || page.round==before &&
                            (to.position()<page.start || to.position()>=page.end))){
                        if(overlap==pager.page)pager.schedule();
                        return;
                    }
                    if(draw){
                        state.invalidSettings=false;
                        state.repairMessage="";
                        state.damaged=false;
                        adjust.setVisibility(View.GONE);
                        state.parent=parentAnchor;
                        session.number++;
                        session.viewedMember=0;
                        state.partial=false;
                        pager.fast.reset();
                        empty.setVisibility(View.GONE);
                    }
                    if(request==Request.RETRY)state.partial=false;
                    state.partial|=page.missing;
                    session.round=page.round;
                    if(reconcile||draw){
                        state.reconcile=false;
                    }
                    session.dirty.clear();
                    state.expansion=page.layout.expansion;
                    if(page.missing&&page.rows.isEmpty()){
                        state.anchor=to;
                        state.retry=true;
                        pager.clear();
                        showRetry();
                        return;
                    }
                    if(page.round.size()==0){
                        ((TextView)empty.getChildAt(0)).setText(otherMatches?"本轮已无可浏览图片":"没有符合条件的图片");
                        empty.setVisibility(View.VISIBLE);
                        hint.setText(otherMatches?"当前范围还有图片，可重新随机":"可在更多中调整范围筛选");
                    }else empty.setVisibility(View.GONE);
                    if(!slide){
                        int pos=page.focus;
                        state.anchor=page.layout.size==0?Anchor.TOP:new Anchor(page.layout.id(pos),pos,to.offset());
                    }
                    if(request==Request.SEEK)pager.grid.recyclerAdapter().replaceNextWindow();
                    pager.publish(page,to,slide,request==Request.SEEK);
                    if(!slide||page.round!=before)session.remember(state.anchor,state.expansion,state.parent);
                    if(!slide || page.round!=before || !selection.picked.isEmpty())mirrorSelection();
                    if(request==Request.RETURN&&state.restorePanel!=null)reopenPanel();
                });
            }catch(RuntimeException failed){
                // Never relax a live query to recover. Prepare a draft on this worker
                // only if the failed settings were already in effect.
                boolean review=failed instanceof ShuffleScope.Missing&&
                        (restore||!draw||scope==null||scope.equals(before.source().limits));
                Round draft=review?repairDraft(before,(ShuffleScope.Missing)failed,restore,signal):null;
                main.post(()->{
                    if(!accept(signal))return;
                    if(failed instanceof ShuffleSource.EntryGone){
                        Ui.toast(activity,failed.getMessage());
                        finish();
                        return;
                    }
                    if(restore&&failed instanceof ShuffleSettings.Damaged corrupt){
                        session.round=corrupt.base;
                        damaged();
                        return;
                    }
                    if(review||restore&&failed instanceof IllegalArgumentException
                            &&session.settings!=null&&session.settings.hasSaved()){
                        if(scopePanel!=null)scopePanel.close();
                        session.round=draft!=null?draft:new Round(before.source().scoped(ShuffleScope.NONE),
                                null,ShuffleSettings.defaults(before.source()).options());
                        state.repairMessage=draft!=null?failed.getMessage():ShuffleScopePanel.UNREADABLE;
                        invalidSettings();
                        return;
                    }
                    if(draw && (pager.page!=null||state.invalidSettings||state.damaged)){
                        Ui.toast(activity,failed instanceof ShuffleScope.TooComplex?failed.getMessage():
                                "所选范围已变化或暂不可用，请重新选择");return;
                    }
                    if(!slide)remember();
                    state.retry=true;
                    pager.clear();
                    showRetry();
                });
            }
        };
        // A quick tag edit may still be queued when the user returns immediately.
        if(!dirty.isEmpty())TaskUi.quickWriteWorker.execute(()->main.post(()->{
            if(active&&work==signal)worker.execute(load);
        }));
        else worker.execute(load);
    }
    private Round repairDraft(Round before,ShuffleScope.Missing missing,boolean restore,CancellationSignal stop){
        var source=before.source().scoped(missing.remaining);
        try{
            source.describe(stop);
            return new Round(source,null,restore?session.settings.restoredOptions():before.options());
        }catch(RuntimeException changed){
            // A second concurrent change must not make this an executable query.
            return null;
        }
    }

    private void damaged(){
        state.damaged=true;
        pager.clear();
        ((TextView)empty.getChildAt(0)).setText("上次顺序无法恢复");
        hint.setText("已保留浏览条件，可在原范围重新随机");
        adjust.setVisibility(View.VISIBLE);
        empty.setVisibility(View.VISIBLE);
        chrome();
    }
    private void invalidSettings(){
        state.expansion=Expansion.NONE;
        state.anchor=state.parent=Anchor.TOP;
        state.partial=state.reconcile=state.retry=state.damaged=false;
        selection.picked.clear();
        state.invalidSettings=true;
        adjust.setVisibility(View.GONE);
        pager.clear();
        ((TextView)empty.getChildAt(0)).setText("上次的浏览范围已失效");
        hint.setText(state.repairMessage+"。请在更多中确认范围筛选");
        empty.setVisibility(View.VISIBLE);
        chrome();
    }

    private boolean accept(CancellationSignal signal){
        if(!active||activity.isFinishing()||work!=signal)return false;
        work=null;
        cancel();
        if(!session.current(activity)){expire();return false;}
        return true;
    }
    private void retry(){
        state.retry=false;
        if(session.round.order()==null)draw(session.round.options());
        else load(Request.RETRY,pager.page==null?state.anchor:pager.anchor(),state.expansion,null);
    }
    private void showRetry(){
        if(!active||activity.isFinishing())return;
        dialog=new GalleryDialogBuilder(activity).setTitle("暂时无法读取图片")
                .setMessage("请检查存储和访问权限后重试。")
                .setPositiveButton("重试",(d,n)->retry())
                .setNegativeButton("返回",(d,n)->finish())
                .setOnCancelListener(d->finish()).show();
    }
}
