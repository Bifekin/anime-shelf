package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import com.animeshelf.app.Models.MediaItem;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import com.animeshelf.app.ShuffleSession.Options;

/** A one-use launch ticket and a rotation-only round. Neither is a normal viewer selection. */
final class ShuffleViewer {
    static final String TICKET="shuffleTicket";
    private static State launch;
    private static final Handler main=new Handler(Looper.getMainLooper());

    private record Retry(ShuffleOrder order,int at,long version,Options options,boolean fresh) {}
    static final class State {
        final String token=UUID.randomUUID().toString();
        final String label;
        ShuffleSource source;
        final long generation;
        ShuffleOrder order;
        Retry retry;
        Options options;
        int index;
        ShuffleEdit edited=ShuffleEdit.NONE;
        long tagOwner;
        List<Long> shownTags=List.of();
        final ShuffleSession session;
        long opening;
        long previous;
        boolean replaced;
        State(ShuffleSession session,int at,long member) {
            this.session=session;
            label=session.scopeLabel();
            generation=session.generation;
            var active=session.round;
            source=active.source().window();
            order=active.order();
            options=active.options();
            index=at;
            opening=member;
        }
        void rollback(){
            if(previous!=0) order.choose(index,previous);
            previous=0;
        }
    }
    static void open(Activity host,ShuffleSession session,int at,long member) {
        if (host.isFinishing() || host.isDestroyed() || !session.current(host)) return;
        var next=new State(session,at,member);
        launch=next;
        String ticket=next.token;
        main.postDelayed(()->{ if (launch!=null && launch.token.equals(ticket)) launch=null; },30_000);
        host.startActivity(new Intent(host,ViewerActivity.class).putExtra(TICKET,ticket));
    }

    static ShuffleViewer take(ViewerActivity host) {
        String ticket=host.getIntent().getStringExtra(TICKET);
        State state=host.getLastNonConfigurationInstance() instanceof State kept?kept:launch;
        if (state==null || !state.token.equals(ticket)) return null;
        if (state==launch) launch=null;
        return new ShuffleViewer(host,state);
    }

    final State state;
    private final ViewerActivity host;
    private final ExecutorService worker=TaskUi.serial("ShuffleViewer");
    private final ShuffleTiles tiles;
    private ShuffleSource source;
    private final Random random=new Random();
    private CancellationSignal task;
    private boolean active,closed,showing;
    private long recorded;
    private AlertDialog panel;
    private Map<Long,MediaItem> window=Map.of();
    private record Page(ShuffleOrder order,int at,long id,Map<Long,MediaItem> images) {}

    private ShuffleViewer(ViewerActivity host,State state) {
        this.host=host;
        this.state=state;
        source=state.source;
        tiles=new ShuffleTiles(host,this);
    }

    boolean current() {
        return !closed && !host.isFinishing() && state.generation==ShuffleHistory.generation(host) && source.current();
    }
    boolean ready() { return active && showing && task==null && current(); }
    boolean busy() { return task!=null; }
    private long currentId() { return state.order==null?0:state.order.ids()[state.index]; }
    String label() { return state.options.favorites()?"收藏重温":"随机浏览"; }

    void resume() {
        if (closed || active) return;
        active=true;
        resumePage();
    }

    void pause() {
        active=false;
        cancel();
        if(host.isFinishing())state.rollback();
        if (panel!=null) { panel.dismiss(); panel=null; }
        conceal();
    }
    void close() {
        closed=true;
        cancel();
        if(!host.isChangingConfigurations())state.rollback();
        worker.shutdownNow();
        tiles.close();
    }
    private void cancel() {
        var previous=task;
        task=null;
        if (previous!=null) TaskUi.worker.execute(previous::cancel);
    }
    private void conceal() {
        showing=false;
        window=Map.of();
        tiles.clear();
        host.concealShuffle();
    }
    void expire() {
        if (host.isFinishing() || closed) return;
        cancel();
        ShuffleHistory.invalidate();
        conceal();
        Ui.toast(host,"随机浏览范围或授权已变化，请重新进入");
        host.finish();
    }

    void changed() {
        if (!active || closed) return;
        cancel();
        conceal();
        resumePage();
    }
    private void resumePage() {
        if (!current()) { expire(); return; }
        var retry=state.retry;
        if (retry==null) {
            request(state.options,state.index,state.opening,state.order==null);
            return;
        }
        // Backgrounding or rotating the viewer must not automatically skip another window.
        if (panel!=null && panel.isShowing()) return;
        panel=new GalleryDialogBuilder(host).setTitle("部分图片暂时无法读取")
                .setMessage("已暂停浏览，请核对存储和访问权限后重试。")
                .setNegativeButton("返回",(dialog,which)->host.finish())
                .setPositiveButton("重试",(dialog,which)->{
                    if (!active || closed || state.retry!=retry || busy()) return;
                    if (!current()) { expire(); return; }
                    panel=null;
                    request(retry.options,retry.at,retry.version,retry.fresh);
                })
                .setOnCancelListener(dialog->host.finish()).show();
    }
    void editedFavorite(long id,boolean before) {
        if (id==currentId()) { state.edited=state.edited.favorite(id,before); state.session.dirty.add(id); }
    }
    void editedRating(long id,int before,int after) {
        if (id==currentId()) { state.edited=state.edited.rating(id,before,after); state.session.dirty.add(id); }
    }
    void shownTags(long id,List<Models.Tag> tags) {
        if (id!=currentId()) return;
        state.tagOwner=id;
        var ids=new ArrayList<Long>(tags.size());
        for (var tag:tags) ids.add(tag.id);
        state.shownTags=ids;
    }
    void editedTags() {
        long id=currentId();
        if (id>0 && id==state.tagOwner) { state.edited=state.edited.tags(id,state.shownTags); state.session.dirty.add(id); }
    }
    void displayed(long id) {
        if (recorded==id || !ready() || currentId()!=id) return;
        recorded=id;
        state.previous=0;
        state.session.displayed(state.source,state.order,state.options,state.index,id,state.replaced);
        state.replaced=false;
        ShuffleHistory.record(state.generation,id,state.order.stack(state.index));
    }
    void settings() {
        if (!ready() || panel!=null && panel.isShowing()) return;
        host.pauseShuffleTimer();
        var opts=state.options;
        panel=ShufflePanel.show(host,state.label,source.favoritesOnly(),source.stackOnly(),
                opts.favorites(),opts.rating(),opts.independent(),state.order.size(),this::restart);
        panel.setOnDismissListener(ignored->{ if (ready()) host.resetShuffleTimer(); });
    }
    void another() {
        if (!ready()) return;
        var o=state.options;
        restart(o.favorites(),o.rating(),o.independent());
    }
    void restart(boolean favorites,int rating,boolean independent) {
        if (!active || !current()) return;
        host.pauseShuffleTimer();
        request(new Options(favorites||source.favoritesOnly(),rating,independent||source.stackOnly()),0,0,true);
    }

    void go(int at) {
        if (!ready()) return;
        if (at>=state.order.size()) { host.shuffleEnd(); return; }
        if (at>=0 && at!=state.index) request(state.options,at,0,false);
    }
    void version(long id) {
        if (!ready() || id==currentId() || state.order.memberIndex(state.index,id)<0) return;
        request(state.options,state.index,id,false);
    }
    int members() { return state.order.memberCount(state.index); }
    int selected() { return state.order.memberIndex(state.index,currentId()); }
    long member(int pos) { return state.order.member(state.index,pos); }
    MediaItem checked(long id) { return window.get(id); }

    private void request(Options options,int at,long version,boolean fresh) {
        cancel();
        var signal=new CancellationSignal();
        task=signal;
        var old=state.order;
        var retry=state.retry;
        var edit=state.edited;
        long allow=edit.id();
        int from=state.index;
        var recent=fresh && retry==null?ShuffleHistory.snapshot():null;
        host.shuffleLoading(fresh);
        ShuffleSource candidate=retry!=null || fresh && old!=null?source.fork():source;
        Runnable resolvePage=()->{
            var order=old;
            int position=at;
            long member=version;
            try {
                signal.throwIfCanceled();
                if (retry!=null) {
                    // Start with clean physical availability, but never draw a new round.
                    var data=candidate.read(options.favorites(),options.rating(),signal);
                    order=retry.order.reconcile(data.ids(),data.stacks(),at,signal::throwIfCanceled);
                    position=order.focus();
                    if (position<0 || order.memberIndex(position,member)<0) member=0;
                } else if (fresh) {
                    var data=candidate.read(options.favorites(),options.rating(),signal);
                    order=new ShuffleOrder(data.ids(),data.stacks(),options.independent(),random,
                            recent.ids(),recent.stacks(),signal::throwIfCanceled);
                }
                boolean switching=member!=0 && state.opening==0;
                Page page=resolve(candidate,order,position,member,options,
                        !fresh && position==from && !switching?edit:ShuffleEdit.NONE,
                        fresh?0:allow,signal);
                if(page!=null)page.order.indexPositions(signal::throwIfCanceled);
                main.post(()->{
                    if (!accept(signal)) return;
                    task=null;
                    state.retry=null;
                    if (page==null) {
                        if (fresh && old!=null) {
                            Ui.toast(host,"当前范围没有符合条件的图片，可调整条件");
                            resumePage();
                        } else {
                            conceal();
                            Ui.toast(host,"当前范围没有符合条件的图片");
                            host.finish();
                        }
                        return;
                    }
                    if (old!=page.order || from!=page.at || page.id!=currentId()) recorded=0;
                    if (fresh || page.id!=allow) state.edited=ShuffleEdit.NONE;
                    state.rollback();
                    state.opening=0;
                    state.replaced|=fresh;
                    state.source=source=candidate;
                    state.order=page.order;
                    state.options=options;
                    state.index=page.at;
                    if (page.order.ids()[page.at]!=page.id) {
                        state.previous=page.order.ids()[page.at];
                        page.order.choose(page.at,page.id);
                    }
                    window=page.images;
                    showing=true;
                    tiles.page();
                    host.displayShuffle(page.order.ids(),page.at,page.images.get(page.id),switching);
                });
            } catch (RuntimeException problem) {
                var pending=new Retry(order,position,member,options,fresh);
                main.post(()->{
                    if (task!=signal || !active || closed) return;
                    if (problem instanceof Unavailable && current()) {
                        task=null;
                        state.retry=pending;
                        conceal();
                        resumePage();
                    } else expire();
                });
            }
        };
        // The quick-tag sheet posts its mutation before navigation. Recheck the
        // scope behind that write, without ever waiting on the main thread.
        if (allow>0) TaskUi.quickWriteWorker.execute(()->main.post(()->{
            if (active && !closed && task==signal) worker.execute(resolvePage);
        }));
        else worker.execute(resolvePage);
    }

    private boolean accept(CancellationSignal signal) {
        if (task!=signal || closed || !active || signal.isCanceled()) return false;
        if (!current()) { expire(); return false; }
        return true;
    }

    /** Only an invalidated window warrants intersecting the whole frozen round again. */
    private Page resolve(ShuffleSource source,ShuffleOrder order,int at,long version,Options opts,ShuffleEdit keep,long edited,
                         CancellationSignal signal) {
        for (int attempt=0;attempt<2;attempt++) {
            if (order.size()==0) return null;
            long id=version!=0?version:order.ids()[at];
            int pos=order.memberIndex(at,id);
            if (pos<0) throw new IllegalStateException();
            int first=Math.max(0,at-2),last=Math.min(order.size()-1,at+2);
            long[] targets=new long[16];
            int n=0;
            targets[n++]=id;
            if (edited!=0) targets[n++]=edited;
            for (int i=first;i<=last;i++) {
                targets[n++]=order.ids()[i];
                if (opts.independent() && order.representative(i)!=order.ids()[i]) targets[n++]=order.representative(i);
            }
            int variants=n;
            for (int i=Math.max(0,pos-2);i<=Math.min(order.memberCount(at)-1,pos+2);i++)
                if (i!=pos) targets[n++]=order.member(at,i);
            var checked=source.verify(Arrays.copyOf(targets,n),opts.favorites(),opts.rating(),keep,signal);
            boolean ok=matches(checked,id,order.stack(at)) && (edited==0 || checked.containsKey(edited));
            for (int i=first;ok && i<=last;i++) {
                long item=order.ids()[i];
                ok=matches(checked,item,order.stack(i));
                if (opts.independent()) ok&=matches(checked,order.representative(i),order.stack(i));
            }
            for (int i=variants;ok && i<n;i++) ok=matches(checked,targets[i],order.stack(at));
            if (ok) return new Page(order,at,id,checked);
            if (attempt!=0) break;
            boolean retain=keep.id()==id && matches(checked,id,order.stack(at));
            var now=source.read(opts.favorites(),opts.rating(),signal,retain?checked.get(id):null);
            order=order.reconcile(now.ids(),now.stacks(),at,signal::throwIfCanceled);
            if (order.size()==0) {
                // Small rounds can lose every candidate in a single failed window.
                for (int i=0;i<n;i++) if (source.unavailable(targets[i])) throw new Unavailable();
                return null;
            }
            at=order.focus();
            edited=0;
            if (!retain || order.ids()[at]!=id) keep=ShuffleEdit.NONE;
            if (at<0 || order.memberIndex(at,version)<0) version=0;
        }
        throw new Unavailable();
    }

    private static final class Unavailable extends IllegalStateException {}

    private static boolean matches(Map<Long,MediaItem> checked,long id,long stack) {
        MediaItem item=checked.get(id);
        return item!=null && item.stackId==stack;
    }

    void thumbnail(ImageView view,long id,long stack,Consumer<MediaItem> bind) {
        tiles.bind(view,id,stack,bind);
    }
    void unbind(ImageView view) { tiles.unbind(view); }
    void enqueue(Runnable work) { if (!closed) worker.execute(work); }

    Map<Long,MediaItem> verifyTiles(long[] ids,CancellationSignal signal) {
        var opts=state.options;
        return source.window().verify(ids,opts.favorites(),opts.rating(),ShuffleEdit.NONE,signal);
    }
}
