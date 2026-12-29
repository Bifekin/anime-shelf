package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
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

    private record Retry(ShuffleOrder order,int at,long version,ShuffleSettings settings,boolean fresh) {}
    static final class State {
        final String token=UUID.randomUUID().toString();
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
        ShuffleScopePanel.Saved restorePanel;
        State(ShuffleSession session,int at,long member) {
            this.session=session;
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
    private ShuffleScopePanel editor;
    private ShuffleScopePanel.Saved pausedPanel;
    private long editorSerial;
    private Map<Long,MediaItem> window=Map.of();
    record Page(ShuffleOrder order,int at,long id,Map<Long,MediaItem> images) {}

    private ShuffleViewer(ViewerActivity host,State state) {
        this.host=host;
        this.state=state;
        source=state.source;
        tiles=new ShuffleTiles(host,this);
    }

    boolean current() {
        return !closed && !host.isFinishing() && !host.isDestroyed()
                && state.generation==ShuffleHistory.generation(host) && source.current();
    }
    boolean ready() { return active && showing && task==null && state.retry==null && current(); }
    boolean busy() { return task!=null; }
    private long currentId() { return state.order==null?0:state.order.ids()[state.index]; }
    boolean editing() { return editor!=null; }

    State retained(){
        state.restorePanel=pausedPanel;
        return state;
    }

    void resume() {
        if (closed || active) return;
        pausedPanel=null;
        active=true;
        resumePage();
    }

    void pause() {
        pausedPanel=editor==null?null:editor.save();
        active=false;
        closeMenus();
        cancel();
        if(host.isFinishing())state.rollback();
        conceal();
    }
    void close() {
        closed=true;
        closeMenus();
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
    private void closeMenus(){
        editorSerial++;
        host.dismissShuffleMenu();
        var open=editor;
        editor=null;
        if(open!=null)open.close();
        if(panel!=null){panel.dismiss();panel=null;}
    }
    private void conceal() {
        showing=false;
        window=Map.of();
        tiles.clear();
        host.concealShuffle();
    }
    void expire() {
        if (host.isFinishing() || closed) return;
        pausedPanel=state.restorePanel=null;
        closeMenus();
        cancel();
        ShuffleHistory.invalidate();
        conceal();
        Ui.toast(host,"随机浏览范围或授权已变化，请重新进入");
        host.finish();
    }

    void changed() {
        if (!active || closed) return;
        closeMenus();
        cancel();
        conceal();
        resumePage();
    }
    private void resumePage() {
        if (!current()) { expire(); return; }
        var retry=state.retry;
        if (retry==null) {
            request(settingsOfPage(),state.index,state.opening,state.order==null);
            return;
        }
        // Backgrounding or rotating the viewer must not automatically skip another window.
        if (panel!=null && panel.isShowing()) return;
        boolean keep=retry.fresh&&state.order!=null;
        panel=new GalleryDialogBuilder(host).setTitle("部分图片暂时无法读取")
                .setMessage("已暂停浏览，请核对存储和访问权限后重试。")
                .setNegativeButton(keep?"保留原轮":"返回",(dialog,which)->cancelRetry(retry,keep))
                .setPositiveButton("重试",(dialog,which)->{
                    if (!active || closed || state.retry!=retry || busy()) return;
                    if (!current()) { expire(); return; }
                    panel=null;
                    request(retry.settings,retry.at,retry.version,retry.fresh);
                })
                .setOnCancelListener(dialog->cancelRetry(retry,keep)).show();
    }
    private void cancelRetry(Retry retry,boolean keep){
        if(!active||closed||state.retry!=retry||busy())return;
        if(!keep){host.finish();return;}
        panel=null;
        state.retry=null;
        resumePage();
    }
    void decodeFailed(){
        if(!ready()||state.order==null)return;
        state.retry=new Retry(state.order,state.index,currentId(),settingsOfPage(),false);
        conceal();
        resumePage();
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
    void settings() { settings(null); }
    private void settings(ShuffleScopePanel.Saved saved) {
        var session=state.session;
        if(!ready()||editing()||session.child||session.round.order()!=state.order)return;
        host.pauseShuffleTimer();
        long serial=++editorSerial;
        long number=session.number;
        java.util.function.BooleanSupplier valid=()->serial==editorSerial&&ready()&&!session.child
                &&number==session.number&&session.round.order()==state.order;
        editor=new ShuffleScopePanel(host,session,"",valid,next->{
            if(!valid.getAsBoolean())return;
            editor=null;
            editorSerial++;
            if(!next.sameFilter(settingsOfPage()))restart(next);
            else host.resetShuffleTimer();
        },()->{
            if(serial!=editorSerial)return;
            editor=null;
            editorSerial++;
            host.resetShuffleTimer();
        });
        editor.show(saved);
    }
    private ShuffleSettings settingsOfPage(){return new ShuffleSettings(source.limits,state.options);}
    void another() {
        restart(settingsOfPage());
    }
    void restart(ShuffleSettings next) {
        if(!ready()||editing()||state.session.child)return;
        var o=next.options();
        var locked=new Options(o.favorites()||source.favoritesOnly(),o.rating(),o.independent()||source.stackOnly());
        request(new ShuffleSettings(next.scope(),locked),0,0,true);
    }

    void go(int at) {
        if (!ready()||editing()) return;
        if (at>=state.order.size()) { host.shuffleEnd(); return; }
        if (at>=0 && at!=state.index) request(settingsOfPage(),at,0,false);
    }
    void version(long id) {
        if (!ready() || editing() || id==currentId() || state.order.memberIndex(state.index,id)<0) return;
        request(settingsOfPage(),state.index,id,false);
    }
    int members() { return state.order.memberCount(state.index); }
    int selected() { return state.order.memberIndex(state.index,currentId()); }
    long member(int pos) { return state.order.member(state.index,pos); }
    MediaItem checked(long id) { return window.get(id); }

    private void request(ShuffleSettings settings,int at,long version,boolean fresh) {
        cancel();
        var options=settings.options();
        var signal=new CancellationSignal();
        task=signal;
        var old=state.order;
        var retry=state.retry;
        var edit=state.edited;
        long allow=edit.id();
        int from=state.index;
        var recent=fresh && retry==null?ShuffleHistory.snapshot():null;
        long roundNumber=state.session.number;
        host.shuffleLoading(fresh);
        ShuffleSource candidate=retry!=null||fresh?source.scoped(settings.scope()):source;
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
                var revision=fresh&&old!=null?candidate.revision(signal):null;
                Page page=resolve(candidate,order,position,member,options,
                        !fresh && position==from && !switching?edit:ShuffleEdit.NONE,
                        fresh?ShuffleEdit.NONE:edit,signal);
                if(page!=null)page.order.indexPositions(signal::throwIfCanceled);
                // Keep the active round, its grants and its return position intact until
                // a replacement really decodes. A cached thumbnail alone is not proof.
                Drawable first=page!=null&&revision!=null
                        ?decodeFirst(page.images.get(page.id),signal):null;
                if(first!=null){
                    try{
                        if(!revision.equals(candidate.revision(signal)))throw new IllegalStateException();
                    }catch(RuntimeException changed){
                        discard(first);
                        throw changed;
                    }
                }
                main.post(()->{
                    if (!accept(signal)){
                        discard(first);
                        return;
                    }
                    task=null;
                    state.retry=null;
                    if(state.session.number!=roundNumber){
                        discard(first);
                        host.finish();
                        return;
                    }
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
                    host.displayShuffle(page.order.ids(),page.at,page.images.get(page.id),switching,first);
                    var saved=state.restorePanel;
                    state.restorePanel=null;
                    if(!fresh&&saved!=null&&saved.matches(state.session,""))settings(saved);
                });
            } catch (RuntimeException problem) {
                var pending=new Retry(order,position,member,settings,fresh);
                main.post(()->{
                    if(!accept(signal))return;
                    task=null;
                    if(problem instanceof ShuffleSource.EntryGone||state.session.number!=roundNumber){
                        conceal();
                        Ui.toast(host,"原浏览范围已失效，请返回重新选择");
                        host.finish();
                    }else if (problem instanceof Unavailable) {
                        state.retry=pending;
                        if(!fresh||old==null)conceal();
                        resumePage();
                    }else if(fresh&&old!=null){
                        state.retry=null;
                        Ui.toast(host,problem instanceof ShuffleScope.TooComplex?problem.getMessage():
                                "所选范围已变化，请重新选择");
                        resumePage();
                    }else if(problem instanceof IllegalArgumentException){
                        conceal();
                        Ui.toast(host,"浏览条件已失效，请返回重新选择");
                        host.finish();
                    }else expire();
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

    private Drawable decodeFirst(MediaItem item,CancellationSignal signal){
        signal.throwIfCanceled();
        try{
            return Objects.requireNonNull(TiledDrawable.open(host.getApplicationContext(),Uri.parse(item.uri)));
        }catch(Exception|OutOfMemoryError failure){
            throw new Unavailable();
        }
    }
    private static void discard(Drawable prepared){
        if(prepared instanceof TiledDrawable tiled)tiled.close();
        if(prepared instanceof android.graphics.drawable.Animatable animated)animated.stop();
    }

    private boolean accept(CancellationSignal signal) {
        if (task!=signal || closed || !active || signal.isCanceled()) return false;
        if (!current()) { expire(); return false; }
        return true;
    }

    /** Only an invalidated window warrants intersecting the whole frozen round again. */
    static Page resolve(ShuffleSource source,ShuffleOrder order,int at,long version,Options opts,ShuffleEdit keep,
                        ShuffleEdit lastEdit,CancellationSignal signal) {
        long edited=lastEdit.id();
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
            if(source.unavailable(id))throw new Unavailable();
            boolean ok=matches(checked,id,order.stack(at)) && (edited==0 || checked.containsKey(edited)||source.unavailable(edited));
            for (int i=first;ok && i<=last;i++) {
                long item=order.ids()[i];
                ok=source.unavailable(item)||matches(checked,item,order.stack(i));
                if (opts.independent()) ok&=source.unavailable(order.representative(i))||matches(checked,order.representative(i),order.stack(i));
            }
            for (int i=variants;ok && i<n;i++) ok=source.unavailable(targets[i])||matches(checked,targets[i],order.stack(at));
            if (ok) return new Page(order,at,id,checked);
            if (attempt!=0) break;
            boolean retain=keep.id()==id && matches(checked,id,order.stack(at));
            // Only the last local edit may leave the round cheaply. The pre-edit predicate
            // still has to pass the live scope, authorization and stack checks.
            int previous=edited==0?-1:order.position(edited);
            boolean local=!retain && previous>=0 && edited!=id && !checked.containsKey(edited)
                    && !source.unavailable(edited) && matches(source.verify(new long[]{edited},opts.favorites(),
                            opts.rating(),lastEdit,signal),edited,order.stack(previous));
            if(local){
                order=order.depart(edited,at,signal::throwIfCanceled);
                attempt--; // This path runs at most once; any other change still gets a full recheck.
            }else{
                // A failed physical read in an adjacent slot never removes that slot for the round.
                var now=source.fork().read(opts.favorites(),opts.rating(),signal,retain?checked.get(id):null);
                order=order.reconcile(now.ids(),now.stacks(),at,signal::throwIfCanceled);
            }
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
