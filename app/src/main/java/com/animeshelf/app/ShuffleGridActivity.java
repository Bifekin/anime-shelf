package com.animeshelf.app;

import android.app.*;
import android.content.Intent;
import android.graphics.Color;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.ShuffleGridWindow.Anchor;
import com.animeshelf.app.ShuffleGridWindow.Expansion;
import com.animeshelf.app.ShuffleSession.Options;
import com.animeshelf.app.ShuffleSession.Round;
import java.util.*;
import java.util.concurrent.ExecutorService;

/** A temporary gallery. Only short-lived tickets cross activity boundaries. */
public final class ShuffleGridActivity extends BaseGalleryActivity {
    static final String TICKET="shuffleGallery";
    private static final Map<String,State> pending=new HashMap<>();
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final class State {
        final String token=UUID.randomUUID().toString();
        final boolean home;
        boolean invalidSettings;
        final ShuffleSession session;
        final ShuffleSelection selection=new ShuffleSelection();
        Anchor anchor=Anchor.TOP,parent=Anchor.TOP;
        Expansion expansion=Expansion.NONE;
        long launchedRound;
        int lastVisible;
        boolean retry,partial;
        State(ShuffleSession session,boolean home){this.session=session;this.home=home;}
    }
    static void openHome(Activity from){
        open(from,new LibraryQuery(),"全部图片",true);
    }
    static void open(Activity from,LibraryQuery query,String label){
        open(from,query,label,false);
    }
    private static void open(Activity from,LibraryQuery query,String label,boolean home){
        if(from.isFinishing()||from.isDestroyed())return;
        if(!ShuffleSource.supports(query)){Ui.toast(from,"此范围暂时无法随机浏览");return;}
        var state=new State(new ShuffleSession(from,query,label),home);
        String key=state.token;
        pending.put(key,state);
        main.postDelayed(()->pending.remove(key),30_000);
        var intent=new Intent(from,ShuffleGridActivity.class).putExtra(TICKET,key);
        if(home)intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        from.startActivity(intent);
        if(home&&Build.VERSION.SDK_INT<34)from.overridePendingTransition(0,0);
    }

    private final ExecutorService worker=TaskUi.serial("ShuffleGrid");
    private State state;
    ShuffleSession session;
    ShuffleGridPager pager;
    private ShuffleSelection selection;
    private TextView title,count,more,hint;
    private ImageButton mix,filter;
    private LinearLayout empty,selectionHost;
    private ProgressBar progress;
    private ShuffleScopePanel scopePanel;
    private AlertDialog dialog;
    private CancellationSignal work;
    private boolean active,blocking,opening;
    private final Runnable showWait=()->{if(active&&blocking)progress.setVisibility(View.VISIBLE);};
    private enum Request { DRAW, RETURN, SLIDE, SEEK, EXPAND, RETRY }

    @Override boolean browsingPage(){return true;}
    @Override protected boolean allowsAutoScan(){return false;}
    @Override public Object onRetainNonConfigurationInstance(){return state;}

    @Override public void finish(){
        super.finish();
        if(state!=null&&state.home&&Build.VERSION.SDK_INT<34)overridePendingTransition(0,0);
    }

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        String key=getIntent().getStringExtra(TICKET);
        state=getLastNonConfigurationInstance() instanceof State retained?retained:pending.remove(key);
        if(state==null||!state.token.equals(key)||!state.session.current(this)){
            expire();return;
        }
        if(state.home&&Build.VERSION.SDK_INT>=34){
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,0,0);
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,0,0);
        }
        session=state.session;
        selection=state.selection;
        setContentView(R.layout.activity_gallery);
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        pager=new ShuffleGridPager(this);
        title=findViewById(R.id.title);
        title.setAccessibilityHeading(true);
        MarqueeTitleUi.enable(title);
        count=findViewById(R.id.titleCount);
        count.setPaddingRelative(Ui.dp(this,8),0,0,0);
        count.setTextSize(13);
        TextView back=findViewById(R.id.btnBack);
        Ui.setVectorIcon(back,R.drawable.ic_nav_back);
        back.setOnClickListener(v->onBackPressed());
        mix=findViewById(R.id.btnSearch);
        filter=findViewById(R.id.btnSort);
        tool(mix,"shuffle","重新随机",()->draw(session.round.options()));
        tool(filter,"filter","筛选",this::filters);
        more=findViewById(R.id.btnSelect);
        Ui.setVectorIcon(more,R.drawable.ic_nav_more);
        more.setTooltipText("更多操作");
        more.setOnClickListener(v->menu());
        selectionHost=findViewById(R.id.selectionBar);
        selectionHost.removeAllViews();
        selectionHost.addView(selection.bar(this));
        empty=findViewById(R.id.empty);
        ((TextView)empty.getChildAt(0)).setText("没有符合条件的图片");
        hint=findViewById(R.id.emptyHint);
        for(int i=0;i<empty.getChildCount();i++)Ui.themeText((TextView)empty.getChildAt(i),Color.TRANSPARENT);
        var range=Ui.button(this,"调整浏览范围");
        ActionStyle.outline(range,false);
        range.setOnClickListener(v->ranges());
        var space=Ui.lp(-2,-2);
        space.topMargin=Ui.dp(this,12);
        empty.addView(range,space);
        progress=new ProgressBar(this);
        progress.setVisibility(View.GONE);
        progress.setContentDescription("正在准备随机浏览");
        int side=Ui.dp(this,36);
        ((FrameLayout)findViewById(R.id.galleryBody)).addView(progress,new FrameLayout.LayoutParams(side,side,Gravity.CENTER));
        chrome();
    }

    private void tool(ImageButton button,String glyph,String label,Runnable run){
        button.setImageDrawable(new ToolbarIcons.Icon(glyph,Color.WHITE));
        button.setContentDescription(label);
        button.setTooltipText(label);
        ActionStyle.icon(button);
        button.setOnClickListener(v->{if(canSeek())run.run();});
    }
    private void chrome(){
        var r=session.round;
        var options=r.options();
        boolean scoped=state.expansion.child();
        boolean selecting=!selection.picked.isEmpty();
        String name=r.source().favoritesOnly()?"收藏重温":
                "全部图片".equals(session.label)?"随机浏览":"随机 · "+session.label;
        if(state.home&&!r.source().limits.empty())name="随机 · "+r.source().names().summary();
        title.setText(selecting?"已选 "+Ui.integer(selection.picked.size())+" 张":scoped?"本轮同叠图片":name);
        int total=scoped&&pager.page!=null?pager.totalItems():r.size();
        count.setText(selecting||r.order()==null?"":Ui.integer(total)+(scoped||options.independent()?" 张":" 项"));
        count.setVisibility(selecting||r.order()==null?View.GONE:View.VISIBLE);
        mix.setVisibility(selecting||scoped||state.invalidSettings?View.GONE:View.VISIBLE);
        filter.setVisibility(selecting||scoped||state.invalidSettings?View.GONE:View.VISIBLE);
        more.setVisibility(selecting?View.GONE:View.VISIBLE);
        boolean applied=!r.source().limits.empty()||options.rating()>0||options.favorites()&&!r.source().favoritesOnly()
                ||options.independent()&&!r.source().stackOnly();
        filter.setSelected(applied);
        filter.setImageDrawable(new ToolbarIcons.Icon("filter",applied?GalleryPalette.of(this).menuAccent(this,palette.tone):Color.WHITE));
        filter.setContentDescription(applied?"筛选，已设置":"筛选");
        if(selecting!=(selectionHost.getVisibility()==View.VISIBLE)){
            selectionHost.setVisibility(selecting?View.VISIBLE:View.GONE);
            pager.insets(selecting);
        }
        selection.refresh();
        if(pageArt!=null)pageArt.refreshControls();
    }

    private void filters(){
        var r=session.round;
        var o=r.options();
        dialog=ShufflePanel.grid(this,session.scopeLabel(),r.source().favoritesOnly(),r.source().stackOnly(),
                o.favorites(),o.rating(),o.independent(),r.size(),r.order()==null?0:r.order().memberTotal(),
                (favorites,rating,independent)->draw(new Options(favorites,rating,independent)));
    }
    private void ranges(){
        if(!canSeek()||!selection.picked.isEmpty()||state.expansion.child())return;
        scopePanel=new ShuffleScopePanel(this,state.home,state.invalidSettings);
        scopePanel.show();
    }

    void applyRange(ShuffleSettings next){
        if(!canSeek()||!selection.picked.isEmpty()||state.expansion.child())return;
        load(Request.DRAW,Anchor.TOP,Expansion.NONE,next.options(),next.scope());
    }

    private void menu(){
        if(!canSeek())return;
        var popup=new PopupMenu(this,more);
        var items=popup.getMenu();
        if(!state.expansion.child())
            items.add("浏览范围").setOnMenuItemClickListener(i->{ranges();return true;});
        items.add("更改视图").setOnMenuItemClickListener(i->{
            DisplayOptions.views(this,more,()->pager.refresh(false));return true;
        });
        var display=getSharedPreferences("display",0);
        boolean names=display.getBoolean("showFilenames",false);
        items.add(names?"隐藏文件名":"显示文件名").setOnMenuItemClickListener(i->{
            display.edit().putBoolean("showFilenames",!names).apply();
            pager.refresh(false);return true;
        });
        if(state.expansion.stack()!=0&&!state.expansion.child())
            items.add("收起堆叠").setOnMenuItemClickListener(i->{collapse();return true;});
        if(state.partial)items.add("重试不可读图片").setOnMenuItemClickListener(i->{retry();return true;});
        popup.show();
    }

    @Override protected void onResume(){
        super.onResume();
        if(isFinishing()||themeRestarting()||session==null)return;
        active=true;
        opening=false;
        if(!session.current(this)){expire();return;}
        selection.attach(this);
        if(state.retry){showRetry();return;}
        if(state.invalidSettings){invalidSettings();return;}
        if(session.round.order()==null){draw(session.round.options());return;}
        var r=session.round;
        if(session.viewed>=0 && session.viewed<r.size()){
            boolean replaced=state.launchedRound!=session.number;
            boolean fromChild=state.expansion.child();
            if(replaced||state.expansion.stack()!=r.order().stack(session.viewed))state.expansion=Expansion.NONE;
            var layout=new ShuffleGridWindow.Layout(r.order(),state.expansion);
            long target=r.order().independent()?r.order().representative(session.viewed):session.viewedMember;
            int pos=layout.locate(target);
            if(replaced||fromChild&&!state.expansion.child()||pos<state.anchor.resolve(layout)||pos>state.lastVisible)
                state.anchor=new Anchor(target,Math.max(0,pos),pager.grid.getHeight()/4);
            session.viewed=-1;
        }
        pager.refresh(!selection.picked.isEmpty());
        load(Request.RETURN,state.anchor,state.expansion,null);
    }
    @Override protected void onPause(){
        active=false;
        if(scopePanel!=null){scopePanel.close();scopePanel=null;}
        if(pager!=null){
            remember();
            cancel();
            selection.detach(this);
            pager.clear();
            if(dialog!=null){dialog.dismiss();dialog=null;}
        }
        super.onPause();
    }
    @Override protected void onStop(){
        if(!isChangingConfigurations())ShuffleHistory.background();
        super.onStop();
    }
    @Override protected void onDestroy(){
        cancel();
        worker.shutdownNow();
        super.onDestroy();
    }
    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(session!=null && !session.current(this))expire();
    }
    private void expire(){
        if(isFinishing())return;
        cancel();
        if(pager!=null)pager.clear();
        Ui.toast(this,"浏览范围或访问权限已变化，请重新进入");
        finish();
    }
    @Override protected void onFilesChanged(){reload();}
    @Override protected void onModelStateChanged(){reload();}
    void reload(){
        if(!active||opening||state.invalidSettings||state.retry||isFinishing())return;
        remember();
        pager.clear();
        if(session.round.order()==null)draw(session.round.options());
        else load(Request.RETURN,state.anchor,state.expansion,null);
    }
    private void remember(){
        if(pager.page!=null&&!pager.page.rows.isEmpty()){
            state.anchor=pager.anchor();
            state.lastVisible=pager.lastVisible();
        }
    }
    @Override public void onBackPressed(){
        if(pager==null){finish();return;}
        if(blocking){cancel();if(pager.page==null)finish();return;}
        if(!selection.picked.isEmpty()){clearSelection();return;}
        if(state.expansion.stack()!=0){collapse();return;}
        super.onBackPressed();
    }
    private void collapse(){
        var back=state.expansion.child()?state.parent:pager.anchor();
        load(Request.EXPAND,back,Expansion.NONE,null);
    }

    boolean canSeek(){
        return active&&!blocking&&!opening&&!state.retry&&!selection.busy()&&!isFinishing();
    }
    boolean interactive(){return canSeek()&&!pager.seeking&&pager.page!=null;}
    boolean loading(){return work!=null;}
    void slide(Anchor anchor){load(Request.SLIDE,anchor,state.expansion,null);}
    void seek(Anchor anchor){load(Request.SEEK,anchor,state.expansion,null);}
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
        if(state.invalidSettings||!canSeek()||!selection.picked.isEmpty())return;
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
        View tile=pager.grid.gridLayoutManager().findViewByPosition(index);
        int y=tile==null?0:tile.getTop()-pager.grid.getPaddingTop();
        load(Request.EXPAND,large?Anchor.TOP:new Anchor(cover.id,at,y),
                new Expansion(cover.stackId,cover.id,large),null);
    }
    void tap(int local,boolean longPress){
        if(!interactive()||local<0||local>=pager.adapter.getCount())return;
        if(!session.current(this)){expire();return;}
        var image=pager.adapter.getItem(local);
        if(longPress||!selection.picked.isEmpty()){
            selection.toggle(image);
            mirrorSelection();
            return;
        }
        int at=session.round.order().position(image.id);
        if(at<0)return;
        remember();
        state.launchedRound=session.number;
        session.viewed=-1;
        opening=true;
        cancel();
        ShuffleViewer.open(this,session,at,image.id);
    }
    void clearSelection(){
        selection.picked.clear();
        mirrorSelection();
    }
    private void mirrorSelection(){
        var adapter=pager.adapter;
        var selected=adapter.getSelected();
        selected.clear();
        if(!selection.picked.isEmpty())for(var row:adapter.getItems()){
            if(selection.picked.containsKey(row.id))selected.add(row.id);
        }
        adapter.setSelectionMode(!selection.picked.isEmpty());
        chrome();
    }

    private void cancel(){
        var signal=work;
        work=null;
        if(signal!=null)TaskUi.worker.execute(signal::cancel);
        main.removeCallbacks(showWait);
        blocking=false;
        if(pager!=null)pager.seeking=false;
        if(progress!=null)progress.setVisibility(View.GONE);
    }
    private void load(Request request,Anchor anchor,Expansion expansion,Options options){
        load(request,anchor,expansion,options,null);
    }
    private void load(Request request,Anchor anchor,Expansion expansion,Options options,ShuffleScope scope){
        if(!active||isFinishing())return;
        if(!session.current(this)){expire();return;}
        cancel();
        var signal=new CancellationSignal();
        work=signal;
        boolean slide=request==Request.SLIDE;
        boolean draw=request==Request.DRAW;
        pager.seeking=request==Request.SEEK;
        blocking=!slide&&!pager.seeking;
        if(blocking)main.postDelayed(showWait,200);
        var before=session.round;
        var recent=draw?recentForDraw():null;
        boolean restore=draw&&scope==null&&before.order()==null;
        int columns=pager.grid.mediaColumns();
        int capacity=slide?pager.slideCapacity():pager.screen()*2;
        var overlap=slide?pager.page:null;
        var dirty=draw?Set.<Long>of():Set.copyOf(session.dirty);
        Runnable load=()->{
            try{
                signal.throwIfCanceled();
                Round r=before;
                if(draw){
                    if(session.settings==null)
                        session.settings=new ShuffleSettings.Store(AppDatabase.get(this),before.source(),state.home);
                    var settings=restore?session.settings.load():
                            new ShuffleSettings(scope==null?before.source().limits:scope,options);
                    var reader=before.source().scoped(settings.scope());
                    r=new Round(reader,null,settings.options()).draw(settings.options(),recent,signal);
                }
                var page=ShuffleGridWindow.read(r,expansion,anchor,columns,capacity,overlap,dirty,signal);
                main.post(()->{
                    if(!accept(signal))return;
                    if(draw&&page.round.size()==0&&before.size()>0){
                        Ui.toast(this,"此范围没有符合条件的图片，已保留原顺序");
                        return;
                    }
                    if(draw && page.missing && page.rows.isEmpty() && before.size()>0){
                        Ui.toast(this,"暂时无法读取新一轮，已保留原顺序");
                        return;
                    }
                    Anchor to=slide?pager.anchor():anchor;
                    if(slide && (overlap!=pager.page || page.round==before &&
                            (to.position()<page.start || to.position()>=page.end))){
                        if(overlap==pager.page)pager.schedule();
                        return;
                    }
                    if(draw){
                        state.invalidSettings=false;
                        session.number++;
                        session.viewedMember=0;
                        state.partial=false;
                        pager.fast.reset();
                        session.settings.save(page.round);
                    }
                    if(request==Request.RETRY)state.partial=false;
                    state.partial|=page.missing;
                    session.round=page.round;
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
                        ((TextView)empty.getChildAt(0)).setText("没有符合条件的图片");
                        empty.setVisibility(View.VISIBLE);
                        hint.setText("请调整附加条件或返回原页面");
                    }else empty.setVisibility(View.GONE);
                    pager.publish(page,to,slide);
                    if(!slide || page.round!=before || !selection.picked.isEmpty())mirrorSelection();
                });
            }catch(RuntimeException failed){
                main.post(()->{
                    if(!accept(signal))return;
                    if(restore&&failed instanceof IllegalArgumentException&&session.settings!=null&&session.settings.hasSaved()){
                        invalidSettings();return;
                    }
                    if(draw && (pager.page!=null||state.invalidSettings)){
                        Ui.toast(this,"所选范围已变化或暂不可用，请重新选择");return;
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
    private void invalidSettings(){
        // A missing/deleted reference must never reopen the whole library.
        state.invalidSettings=true;
        pager.clear();
        ((TextView)empty.getChildAt(0)).setText("上次的浏览范围已失效");
        hint.setText("请重新选择范围，原入口的限制仍然保留");
        empty.setVisibility(View.VISIBLE);
        chrome();
    }

    private boolean accept(CancellationSignal signal){
        if(!active||isFinishing()||work!=signal)return false;
        work=null;
        cancel();
        if(!session.current(this)){expire();return false;}
        return true;
    }
    private void retry(){
        state.retry=false;
        if(session.round.order()==null)draw(session.round.options());
        else load(Request.RETRY,pager.page==null?state.anchor:pager.anchor(),state.expansion,null);
    }
    private void showRetry(){
        if(!active||isFinishing())return;
        dialog=new GalleryDialogBuilder(this).setTitle("暂时无法读取图片")
                .setMessage("请检查存储和访问权限后重试。")
                .setPositiveButton("重试",(d,n)->retry())
                .setNegativeButton("返回",(d,n)->finish())
                .setOnCancelListener(d->finish()).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==TagEditorActivity.REQUEST&&result==RESULT_OK&&selection!=null){
            session.dirty.addAll(selection.picked.keySet());
            clearSelection();
        }
    }
}
