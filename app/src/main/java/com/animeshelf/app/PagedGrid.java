package com.animeshelf.app;

import android.app.Activity;
import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;

public final class PagedGrid implements AutoCloseable, MediaFastScroll.Target {
    private static final int PAGE=240;
    private static final int WINDOW=PAGE*4;
    static final int MAX_INLINE_DISPLAY=1200;
    static final int ANCHOR_SHIFT=8;
    static final int ANCHOR_STRIDE=1<<ANCHOR_SHIFT;
    private static final int ANCHOR_MASK=ANCHOR_STRIDE-1;
    final Activity activity;
    final AppDatabase db;
    final MediaAdapter adapter;
    final MediaRecyclerView grid;
    final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new LinkedBlockingQueue<>());
    final IntConsumer changed;
    final MediaFastScroll fastScroll;
    private final RecyclerView.OnScrollListener scrollListener;
    public LibraryQuery query=new LibraryQuery();
    public int total;
    public String selectionToken;
    private long selectionHash;
    private int selectionCount=-1;
    private volatile int generation;
    private int seekGeneration;
    private int windowStart,windowEnd;
    private volatile int pendingSeek=-1;
    private boolean pendingSmoothSeek;
    private int pendingSmoothFrom=-1;
    private Runnable smoothStart;
    private boolean busy,closed,initialized,queryFailed;
    private ScrollIndex index=ScrollIndex.EMPTY;
    private InlineStackOrder expandedOrder;
    private List<Models.MediaItem> baseWindow=List.of();
    private final Set<Long> expandedStacks=new LinkedHashSet<>();
    private final Set<Long> loadingStacks=new HashSet<>();
    private final Map<Long,List<Models.MediaItem>> expandedMembers=new HashMap<>();
    private final Map<Long,Long> expandedCovers=new HashMap<>();
    private boolean sessionExpandAll,inlineExpandAll;
    private final Set<Long> inlineCollapsed=new HashSet<>();
    private final Map<Long,Long> selectedInlineCovers=new HashMap<>();
    private LibraryQuery pendingQuery;
    private Position pendingPosition;
    private Position beforeFilename;
    private Long beforeFilenameEpoch;
    private Position masonryViewer;
    private java.text.SimpleDateFormat dateLabel;
    private final Date scratchDate=new Date();
    private java.util.function.Consumer<Exception> loadError;
    private int lastScrollFirst=-1,lastPrefetchStart=-1,lastPrefetchEnd=-1;
    Runnable scrollSettled=()->{};

    record Position(long[] ids,int index,int prefix,int offset,long stack,int height) {
        Position(long[] ids,int index,int prefix,int offset,long stack){this(ids,index,prefix,offset,stack,0);}
        Position(long[] ids,int index,int prefix,int offset){this(ids,index,prefix,offset,0);}
        int locate(Map<Long,Integer> positions,int count){
            for(long id:ids){
                Integer found=positions.get(id);
                if(found!=null)return found;
            }
            return Math.max(0,Math.min(index,count-1));
        }
        int locate(ScrollIndex positions,int count){
            for(long id:ids){
                int found=positions.position(id);
                if(found>=0)return found;
            }
            return Math.max(0,Math.min(index,count-1));
        }
    }

    /** Primitive open-addressing long->int map avoiding boxed Long/Integer HashMap.Node overhead at 100k+ scale. */
    private static final class LongIntMap {
        private long[] keys;
        private int[] values;
        private int mask;
        private int size;
        private int threshold;
        private boolean hasZero;
        private int zeroValue;

        LongIntMap(int expected){
            int cap=16;
            int minCap=Math.max(16,(int)(expected/0.65f)+1);
            while(cap<minCap&&cap<(1<<30))cap<<=1;
            keys=new long[cap];
            values=new int[cap];
            mask=cap-1;
            threshold=(int)(cap*0.65f);
        }

        void put(long key,int value){
            if(key==0L){
                hasZero=true;
                zeroValue=value;
                return;
            }
            if(size>=threshold)rehash();
            int slot=mix(key)&mask;
            while(true){
                long k=keys[slot];
                if(k==0L){
                    keys[slot]=key;
                    values[slot]=value;
                    size++;
                    return;
                }
                if(k==key){
                    values[slot]=value;
                    return;
                }
                slot=(slot+1)&mask;
            }
        }

        int get(long key){
            if(key==0L)return hasZero?zeroValue:-1;
            int slot=mix(key)&mask;
            while(true){
                long k=keys[slot];
                if(k==0L)return -1;
                if(k==key)return values[slot];
                slot=(slot+1)&mask;
            }
        }

        private void rehash(){
            long[] oldKeys=keys;
            int[] oldValues=values;
            int newCap=oldKeys.length<<1;
            keys=new long[newCap];
            values=new int[newCap];
            mask=newCap-1;
            threshold=(int)(newCap*0.65f);
            for(int i=0;i<oldKeys.length;i++){
                long k=oldKeys[i];
                if(k!=0L){
                    int slot=mix(k)&mask;
                    while(keys[slot]!=0L)slot=(slot+1)&mask;
                    keys[slot]=k;
                    values[slot]=oldValues[i];
                }
            }
        }

        private static int mix(long x){
            x^=(x>>>33);
            x*=0xff51afd7ed558ccdL;
            x^=(x>>>33);
            return (int)x;
        }
    }

    interface IdOrder {
        int position(long id);
        long idAt(int position);
        int size();
    }

    static final class ScrollIndex implements IdOrder {
        static final ScrollIndex EMPTY=new ScrollIndex(
                new long[0],0,new LongIntMap(16),
                0,new long[0],null,null,null,null,
                0L,null,0L);
        Map<Long, StackSelection.Card> stacks = Map.of();
        Map<Long,Integer> stackSizes=Map.of();
        int stackExtras;
        boolean flatMatches;
        Map<Long,Long> similarLeaders=Map.of();
        String browseRevision;
        Map<String,Integer> sectionCounts;
        MediaSections.DateRuns dateRuns;
        final long[] ids;
        final int size;
        private final LongIntMap positions;
        final int anchorCount;
        final long[] anchorIds;
        final long[] anchorNumeric;
        final String[] anchorText;
        final String[] anchorSortText;
        final boolean[] anchorCursorValid;
        final long lastNumeric;
        final String lastText;
        final long idsHash;
        final String[] formattedAnchorCache;
        String formattedLastCache;

        ScrollIndex(long[] ids,int size,LongIntMap positions,
                    int anchorCount,long[] anchorIds,long[] anchorNumeric,
                    String[] anchorText,String[] anchorSortText,boolean[] anchorCursorValid,
                    long lastNumeric,String lastText,long idsHash){
            this.ids=ids;
            this.size=size;
            this.positions=positions;
            this.anchorCount=anchorCount;
            this.anchorIds=anchorIds;
            this.anchorNumeric=anchorNumeric;
            this.anchorText=anchorText;
            this.anchorSortText=anchorSortText;
            this.anchorCursorValid=anchorCursorValid;
            this.lastNumeric=lastNumeric;
            this.lastText=lastText;
            this.idsHash=idsHash;
            this.formattedAnchorCache=anchorCount>0?new String[anchorCount]:null;
        }

        // Share the completed order, but keep UI formatting caches private to each pager.
        ScrollIndex freshView(){
            ScrollIndex view=new ScrollIndex(ids,size,positions,anchorCount,anchorIds,anchorNumeric,anchorText,
                    anchorSortText,anchorCursorValid,lastNumeric,lastText,idsHash);
            view.stacks=stacks;
            view.stackSizes=stackSizes;
            view.stackExtras=stackExtras;
            view.flatMatches=flatMatches;
            view.browseRevision=browseRevision;
            view.sectionCounts=sectionCounts;
            view.dateRuns=dateRuns;
            return view;
        }

        @Override public int size(){return size;}
        boolean isEmpty(){return size==0;}
        @Override public long idAt(int index){return ids[index];}
        @Override public int position(long id){return positions.get(id);}
        int anchorCount(){return anchorCount;}
        int sampleSlot(int position){return Math.min(anchorCount-1,position>>>ANCHOR_SHIFT);}
        boolean isLast(int position){return size>0&&position==size-1;}

        LibraryQuery.PageCursor anchorCursor(LibraryQuery spec,int anchorIdx){
            if(!spec.supportsKeyset()||anchorIdx<0||anchorIdx>=anchorCount
                    ||anchorCursorValid==null||!anchorCursorValid[anchorIdx]){
                return null;
            }
            if("name".equals(spec.sort)){
                String sortText=anchorSortText!=null?anchorSortText[anchorIdx]:null;
                return sortText==null?null:new LibraryQuery.PageCursor(0L,sortText,anchorIds[anchorIdx]);
            }
            if(anchorNumeric==null)return null;
            return new LibraryQuery.PageCursor(anchorNumeric[anchorIdx],null,anchorIds[anchorIdx]);
        }

        List<Long> idList(){
            return new AbstractList<Long>(){
                @Override public Long get(int i){return ids[i];}
                @Override public int size(){return size;}
            };
        }
    }

    static final class IndexedRange {
        private IdOrder order;
        private int inlineGeneration=-1,seekGeneration;
        private int start;
        private final Set<Long> before;
        private final boolean select;
        private int end=-1;
        final Set<Long> changes=new LinkedHashSet<>();

        IndexedRange(IdOrder order,int start,Set<Long> selected,boolean select){
            this.order=order;
            this.start=start;
            before=new HashSet<>(selected);
            this.select=select;
        }

        // Inline expansion only keeps the current page's member IDs. Translate the drag
        // origin by the retained endpoint's displacement; it may be outside this window.
        // move() visits only the delta from the previous endpoint, never unloaded rows.
        private boolean rebase(IdOrder next,long previous){
            if(end<0||order.idAt(end)!=previous)return false;
            int now=next.position(previous);
            if(now<0)return false;
            start+=now-end;
            end=now;
            order=next;
            return true;
        }

        boolean move(Set<Long> selected,long id){
            int next=order.position(id);
            if(next<0||next==end)return false;
            changes.clear();
            int low=Math.min(start,next),high=Math.max(start,next);
            if(end<0)apply(selected,low,high);
            else{
                int previousLow=Math.min(start,end),previousHigh=Math.max(start,end);
                restore(selected,previousLow,low-1);
                restore(selected,high+1,previousHigh);
                apply(selected,low,previousLow-1);
                apply(selected,previousHigh+1,high);
            }
            end=next;
            return true;
        }

        private void apply(Set<Long> selected,int from,int to){
            for(int at=from;at<=to;at++){
                long id=order.idAt(at);
                if(select?selected.add(id):selected.remove(id))changes.add(id);
            }
        }

        private void restore(Set<Long> selected,int from,int to){
            for(int at=from;at<=to;at++){
                long id=order.idAt(at);
                if(before.contains(id)?selected.add(id):selected.remove(id))changes.add(id);
            }
        }
    }

    IndexedRange startRange(long id,long prior,Set<Long> selected,boolean select){
        IdOrder order=displayOrder();
        int tapped=order.position(id);
        if(tapped<0)return null;
        int anchor=order.position(prior);
        boolean windowed=inlineExpandAll;
        if(windowed&&anchor>=0){
            // A previous tap outside this window no longer has its expanded siblings.
            // Do not extend a new gesture across partially represented stacks.
            int card=index.position(representativeId(prior));
            if(card<windowStart||card>=windowEnd)anchor=-1;
        }
        IndexedRange range=new IndexedRange(order,anchor<0?tapped:anchor,selected,select);
        range.seekGeneration=seekGeneration;
        if(windowed)range.inlineGeneration=generation;
        return range;
    }

    boolean currentRange(IndexedRange range,long previous){
        if(!initialized||closed||range.seekGeneration!=seekGeneration)return false;
        IdOrder current=displayOrder();
        if(range.order==current)return true;
        if(!inlineExpandAll||range.inlineGeneration!=generation)return false;
        int card=index.position(representativeId(previous));
        return card>=windowStart&&card<windowEnd&&range.rebase(current,previous);
    }
    private IdOrder displayOrder(){return expandedOrder==null?index:expandedOrder;}
    int displayedTotal(){
        if(!inlineExpandAll)return displayOrder().size();
        int count=index.size()+index.stackExtras;
        for(long stack:inlineCollapsed)count-=index.stackSizes.getOrDefault(stack,1)-1;
        return count;
    }
    long representativeId(long id){return expandedOrder==null?id:expandedOrder.representative(id);}

    long[] expandedStackOrder(Models.MediaItem item){
        List<Models.MediaItem> group=expandedMembers.get(item.stackId);
        // Keep the optional Intent payload bounded even for exceptionally large stacks.
        if(group==null||group.size()>8192)return null;
        long[] order=new long[group.size()];
        boolean found=false;
        for(int i=0;i<order.length;i++){
            order[i]=group.get(i).id;
            found|=order[i]==item.id;
        }
        return found?order:null;
    }

    private List<Long> orderedSelection(Set<Long> selection){
        List<Long> result=new ArrayList<>(selection.size());
        IdOrder order=displayOrder();
        if(inlineExpandAll && adapter.selected.hasInlineRanks()){
            result.addAll(selection);
            result.sort(Comparator.comparingLong(id->{
                Long saved=adapter.selected.inlineRank(id);
                if(saved!=null)return saved;
                return expandedOrder==null?InlineStackOrder.rank(index.position(id),0):expandedOrder.currentRank(id);
            }));
        }else if(selection.size()<order.size()/8){
            result.addAll(selection);
            result.sort(Comparator.comparingInt(id->{
                int pos=order.position(id);
                return pos>=0?pos:Integer.MAX_VALUE;
            }));
        }else{
            for(int i=0;i<order.size();i++){
                long id=order.idAt(i);
                if(selection.contains(id))result.add(id);
            }
            for(long id:selection)if(order.position(id)<0)result.add(id);
        }
        return result;
    }

    private boolean forceExpanded;
    private Boolean albumFlat;
    private boolean albumRuleChanged;
    private StackView lastPreference;
    private Runnable stackViewChanged;
    private static final String STACK_VIEW="mediaStackView";

    enum StackView { FOLDED, FLAT, INLINE }
    void albumView(Boolean flat){
        if(!java.util.Objects.equals(albumFlat,flat))albumRuleChanged=true;
        albumFlat=flat;
    }
    boolean supportsStackView(){
        return !closed&&!forceExpanded&&activeQuery()!=null&&activeQuery().canFoldStacks();
    }
    boolean temporaryStackView(){
        return temporaryStackView(activeQuery());
    }
    private boolean temporaryStackView(LibraryQuery scope){
        return "globalSearch".equals(scope.mode)||managingSearch()||("smart".equals(scope.mode)&&albumFlat!=null);
    }
    private StackView preference(){
        String raw=activity.getSharedPreferences("display",0).getString(STACK_VIEW,"");
        return "FLAT".equals(raw)?StackView.FLAT:"INLINE".equals(raw)?StackView.INLINE:StackView.FOLDED;
    }
    StackView stackView(){
        return sessionExpandAll?StackView.FLAT:inlineExpandAll?StackView.INLINE:StackView.FOLDED;
    }
    private void initialStackView(LibraryQuery scope,boolean inline){
        albumRuleChanged=false;
        lastPreference=null;
        StackView mode=StackView.FOLDED;
        if(!forceExpanded&&scope.canFoldStacks()){
            if(!temporaryStackView(scope))mode=lastPreference=preference();
            else if("smart".equals(scope.mode)&&Boolean.TRUE.equals(albumFlat)
                    ||"globalSearch".equals(scope.mode)&&!scope.foldStacks)mode=StackView.FLAT;
            if(inline&&mode!=StackView.FLAT)mode=StackView.INLINE;
        }
        sessionExpandAll=mode==StackView.FLAT;
        inlineExpandAll=mode==StackView.INLINE;
        inlineCollapsed.clear();
    }
    boolean stackViewNeedsReset(){
        return hasExpandedStacks()||!temporaryStackView()&&preference()!=StackView.FOLDED;
    }
    void observeStackView(Runnable update){stackViewChanged=update;}
    void chooseStackView(StackView view){
        if(!supportsStackView())return;
        if(!temporaryStackView()){
            lastPreference=view;
            activity.getSharedPreferences("display",0).edit().putString(STACK_VIEW,view.name()).apply();
        }
        switch(view){
            case FOLDED->collapseAllStacks();
            case FLAT->expandAllFlatStacks();
            case INLINE->expandAllInlineStacks();
        }
    }
    private static final int INLINE_GROUP_LIMIT=480;
    java.util.function.Consumer<String> searchProgress;
    java.util.function.Consumer<List<Models.MediaItem>> firstSearchPage;
    java.util.function.Consumer<Runnable> deferSearchIndex;
    String firstSearchRevision;
    private boolean oversized(ScrollIndex loaded){
        for(int size:loaded.stackSizes.values())if(size>INLINE_GROUP_LIMIT)return true;
        return false;
    }
    void forceExpanded() { forceExpanded=true; }

    public PagedGrid(Activity activity,MediaRecyclerView grid,MediaAdapter items,IntConsumer changed){
        this.activity=activity;this.grid=grid;db=AppDatabase.get(activity);adapter=items;this.changed=changed;
        fastScroll=new MediaFastScroll(grid,this);
        fastScroll.setSectionLabelProvider(grid::currentSectionLabel);
        grid.setTouchOverlay(fastScroll);
        grid.setPagedHost(this);
        grid.recyclerAdapter().setOnStackClick(this::toggleStackExpand);
        grid.recyclerAdapter().setOnStackOpen(stack -> StackUi.openStackGrid(activity,stack,query));
        grid.setSectionFallbackProvider(()->label(firstVisibleIndex()));
        adapter.selectionOrder=this::orderedSelection;
        grid.setVerticalScrollBarEnabled(false);
        scrollListener=new RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(@NonNull RecyclerView view,int state){
                if(state==RecyclerView.SCROLL_STATE_DRAGGING)masonryViewer=null;
                if(state==RecyclerView.SCROLL_STATE_IDLE){
                    scrollSettled.run();
                    checkVisibleEdges();
                }
            }
            @Override public void onScrolled(@NonNull RecyclerView view,int dx,int dy){
                int first=grid.firstVisibleAdapterPosition();
                int last=grid.lastVisibleAdapterPosition();
                int visible=first>=0&&last>=first?(last-first+1):0;
                onMediaScroll(first,visible,grid.recyclerAdapter().getItemCount(),dy!=0,dy);
            }
        };
        grid.addOnScrollListener(scrollListener);
    }

    private int adjacentThreshold(){
        if(!grid.isJustified()&&!grid.isMasonry())return Math.max(36,grid.mediaColumns()*16);
        // Keep roughly a screen and two rows in reserve, without overlapping both page edges.
        return Math.max(24,Math.min(PAGE/2,grid.estimatedScreenItems()+2*grid.estimatedColumns()));
    }

    private void checkVisibleEdges(){
        if(closed||!initialized||busy||pendingSeek>=0||fastScroll.dragging())return;
        int first=grid.firstVisibleAdapterPosition(),last=grid.lastVisibleAdapterPosition();
        if(first<0||last<first)return;
        checkEdges(first,last+1,grid.recyclerAdapter().getItemCount());
    }

    private void checkEdges(int first,int end,int count){
        int threshold=adjacentThreshold();
        if(first<threshold&&windowStart>0)requestAdjacent(true);
        else if(end>=count-threshold&&windowEnd<total)requestAdjacent(false);
    }

    // An explicit jump inside the loaded window takes effect on the next layout. An older
    // adjacent read must not restore the still-visible row over that destination.
    private final android.view.View.OnLayoutChangeListener recheckEdges=new android.view.View.OnLayoutChangeListener(){
        @Override public void onLayoutChange(android.view.View view,int l,int t,int r,int b,int ol,int ot,int or,int ob){
            view.removeOnLayoutChangeListener(this);
            if(!grid.isSmoothScrolling())checkVisibleEdges();
        }
    };

    void onMediaScroll(int first,int visible,int count){
        onMediaScroll(first,visible,count,true);
    }

    void onMediaScroll(int first,int visible,int count,boolean userScrolled){
        onMediaScroll(first,visible,count,userScrolled,0);
    }

    private void onMediaScroll(int first,int visible,int count,boolean userScrolled,int dy){
        if(userScrolled)fastScroll.scrolled();
        else fastScroll.syncPosition();
        // A tall tile can stay first as another column advances. A zero-delta callback
        // after a prepend/trim only renumbers the window; it must not reverse prefetch.
        boolean masonry=grid.isMasonry();
        int direction=masonry?Integer.signum(dy):Integer.compare(first,lastScrollFirst);
        if(lastScrollFirst<0&&direction==0)direction=1;
        lastScrollFirst=first;
        if(visible==0||closed||!initialized||fastScroll.dragging())return;
        if(direction!=0&&pendingSeek<0&&adapter.getCount()>0){
            int lookahead=grid.estimatedColumns()*PerformanceBudget.prefetchRows();
            // The loader takes at most 18 items from start. Keep the nearest items in reverse too.
            if(grid.isJustified()||masonry)lookahead=Math.min(18,lookahead);
            int start,end;
            if(direction>0){
                int lastVisible=grid.lastMediaPosition();
                start=lastVisible>=0?lastVisible+1:0;
                end=Math.min(adapter.getCount(),start+lookahead);
            }else{
                end=Math.max(0,grid.firstMediaPosition());
                start=Math.max(0,end-lookahead);
            }
            if(start<end&&(start!=lastPrefetchStart||end!=lastPrefetchEnd)){
                lastPrefetchStart=start;
                lastPrefetchEnd=end;
                grid.prefetchMediaRange(start,end);
            }
        }
        if(busy||pendingSeek>=0||grid.isSmoothScrolling())return;
        checkEdges(first,first+visible,count);
    }

    private String similarRun="";
    private String restoringRun="";
    private Position restoringPosition;

    public String similarRun(){return similarRun;}

    public void saveSimilarAnchor(android.os.Bundle out){
        Position pos=pendingQuery!=null?pendingPosition:position();
        if(pos==null||pos.ids.length==0)return;
        out.putString("anchorRun",similarRun.isEmpty()?restoringRun:similarRun);
        out.putLongArray("anchorIds",pos.ids);
        out.putInt("anchorIndex",pos.index);
        out.putInt("anchorOffset",pos.offset);
        out.putLong("anchorLeader",index.similarLeaders.getOrDefault(pos.ids[0],0L));
    }

    public void restoreSimilarAnchor(android.os.Bundle state){
        long[] ids=state.getLongArray("anchorIds");
        if(ids==null||ids.length==0)return;
        restoringPosition=new Position(ids,state.getInt("anchorIndex"),-1,state.getInt("anchorOffset"),
                state.getLong("anchorLeader"));
        restoringRun=state.getString("anchorRun","");
    }

    public long[] groupNeighbors(long id,long leader){
        int at=index.position(id);
        if(at<0)return new long[0];
        long[] nearby=new long[16];
        int n=0;
        for(int step:new int[]{1,-1}){
            for(int i=at+step;i>=0&&i<index.size()&&n<nearby.length;i+=step){
                long other=index.idAt(i);
                if(index.similarLeaders.getOrDefault(other,0L)!=leader)break;
                nearby[n++]=other;
            }
        }
        return Arrays.copyOf(nearby,n);
    }

    public void returnToImage(long id){
        if(id<=0||!initialized||(!query.similarClusters()&&query.searchSignal==null))return;
        int at=index.position(grid.isMasonry()?representativeId(id):id);
        if(at<0)return;
        if(grid.isMasonry()){
            if(grid.isMediaVisible(id))return;
            if(at>=windowStart&&at<windowEnd)grid.restoreAnchor(new long[]{id,0});
            else seek(at);
            return;
        }
        int local=at-windowStart;
        if(local>=0&&local<adapter.getCount()&&local>=grid.firstMediaPosition()&&local<=grid.lastMediaPosition())return;
        if(local>=0&&local<adapter.getCount())grid.restoreAnchor(new long[]{id,0});
        else seek(at);
    }

    public void changeSimilarQuery(LibraryQuery next){
        if(!hasLoadedOrPending()){
            load(next,restoringPosition);
            return;
        }
        Position old=pendingQuery!=null?pendingPosition:position();
        if(old!=null&&old.ids.length>0){
            long id=old.ids[0];
            old=new Position(new long[]{id},0,-1,old.offset,index.similarLeaders.getOrDefault(id,0L));
        }
        reload(next,old);
    }

    private Position similarAnchor(ScrollIndex loaded,Position pos,String run,String previous){
        if(pos==null||pos.ids.length==0||!run.equals(previous))return null;
        if(loaded.position(pos.ids[0])>=0)return pos;
        long leader=pos.stack;
        if(leader>0){
            for(int i=0;i<loaded.size();i++){
                long id=loaded.idAt(i);
                if(loaded.similarLeaders.getOrDefault(id,0L)==leader)
                    return new Position(new long[]{id},i,-1,pos.offset);
            }
        }
        return pos.ids.length==1?null:pos;
    }

    private android.os.CancellationSignal searchSignal;

    void cancelSearch(){
        grid.removeOnLayoutChangeListener(recheckEdges);
        firstSearchRevision=null;
        ++generation;
        if(searchSignal!=null)searchSignal.cancel();
        worker.getQueue().clear();
        busy=false;
        pendingSeek=-1;
        pendingQuery=null;
        pendingPosition=null;
    }

    void resumeSearch(){
        loadingStacks.clear();
        searchSignal=query.searchSignal=new android.os.CancellationSignal();
    }
    int rawSearchCount(){return index.size()+index.stackExtras;}
    List<Long> searchOrder(){return index.idList();}
    boolean hasSearchId(long id){return index.position(id)>=0;}
    String searchRevision(){return index.browseRevision;}

    private boolean restrictedGallery, recheckAccess;

    // Gallery hosts call this on entry and when resuming. A changed selected-photos set need
    // not change either the permission bits or the library revision.
    boolean onGalleryResume(){
        boolean previous=restrictedGallery;
        restrictedGallery=!new IntegrityLibraryAccess(activity).fullMediaGrant();
        recheckAccess=restrictedGallery;
        return previous||restrictedGallery;
    }

    public void load(LibraryQuery source){load(source,null);}

    void load(LibraryQuery source,Position position){load(source,position,false);}
    void load(LibraryQuery source,Position position,boolean inline){
        if(closed)return;
        initialStackView(source,inline);
        resetWindow(source);
        reload(query,position);
    }

    private void resetWindow(LibraryQuery source){
        initialized=false;total=0;selectionToken=null;selectionCount=-1;selectionHash=0L;
        clearInline();
        baseWindow=List.of();
        grid.setInlineStacks(null,Map.of());
        index=ScrollIndex.EMPTY;windowStart=windowEnd=0;
        query=LibraryQuery.parse(source.json());
        grid.prepareWindow(query,Map.of(),true);
        adapter.setSelectionMode(false);
        adapter.setItems(Collections.emptyList());
        changed.accept(0);
    }

    private long[] pendingSelection;
    private String pendingSelectionToken;
    private boolean managingSearch(){
        return activity.getIntent().getBooleanExtra("searchManage",false);
    }

    void restoreSelection(long[] small,String token){
        pendingSelection=small;pendingSelectionToken=token;
    }
    void reorder(LibraryQuery source){
        if(!closed)reload(source,pendingQuery!=null?pendingPosition:position());
    }
    // Retain only the nearby IDs and the row offset. Never keep an old selection or result list.
    void saveFilenameAnchor(android.os.Bundle state){
        if(beforeFilename==null||beforeFilenameEpoch==null||activeQuery().filename.isEmpty())return;
        var pos=beforeFilename;
        state.putLongArray("filenameAnchor",pos.ids);
        state.putInt("filenameIndex",pos.index);
        state.putInt("filenameOffset",pos.offset);
        state.putLong("filenameStack",pos.stack);
        state.putInt("filenameHeight",pos.height);
        state.putLong("filenameEpoch",beforeFilenameEpoch);
    }

    void restoreFilenameAnchor(android.os.Bundle state){
        if(state==null||activeQuery().filename.isEmpty())return;
        long[] ids=state.getLongArray("filenameAnchor");
        if(ids==null||ids.length==0)return;
        beforeFilename=new Position(ids,state.getInt("filenameIndex"),-1,state.getInt("filenameOffset"),
                state.getLong("filenameStack"),state.getInt("filenameHeight"));
        beforeFilenameEpoch=state.getLong("filenameEpoch");
    }

    public void filter(LibraryQuery source){
        if(closed)return;
        if(!hasLoadedOrPending()&&adapter.getCount()==0){load(source);return;}
        adapter.setSelectionMode(false);
        changed.accept(total);
        LibraryQuery previous=activeQuery();
        LibraryQuery comparison=LibraryQuery.parse(source.json());
        comparison.foldStacks=previous.foldStacks;
        comparison.checkMediaGrants=previous.checkMediaGrants;
        boolean same=previous.json().equals(comparison.json());
        Position anchor=!same?null:pendingQuery!=null?pendingPosition:position();
        if(!same){
            // FolderPosition already owns folder history. Dedicated result managers have their own order.
            if(("filter".equals(source.mode)||LibraryInsights.MODE.equals(source.mode))
                    &&source.mode.equals(previous.mode)&&source.filter.equals(previous.filter)
                    &&source.rule.equals(previous.rule)){
                if(previous.filename.isEmpty()&&!source.filename.isEmpty()){
                    beforeFilename=pendingQuery!=null?pendingPosition:position();
                    beforeFilenameEpoch=db.cachedFileEpoch();
                }else if(!previous.filename.isEmpty()&&source.filename.isEmpty()
                        &&java.util.Objects.equals(beforeFilenameEpoch,db.cachedFileEpoch())){
                    anchor=beforeFilename;
                }
            }
            if(source.filename.isEmpty()){beforeFilename=null;beforeFilenameEpoch=null;}
            initialStackView(source,false);
        }
        reload(source,anchor);
    }

    public void refreshVisible(MediaRecyclerView grid){
        refreshAt(pendingQuery!=null?pendingPosition:position());
    }

    void refreshAt(Position anchor){
        if(closed)return;
        if(pendingQuery!=null)reload(pendingQuery,pendingPosition);
        else if(initialized||queryFailed&&query.ordinaryGallery())reload(query,anchor);
    }

    public boolean ready(){return initialized;}
    // A still-painted page can belong to the preceding filter while a query loads or fails.
    boolean canShuffle(LibraryQuery shown){
        return !closed && initialized && !queryFailed && pendingQuery==null && shown==query
                && !adapter.isSelectionMode() && !activity.getIntent().getBooleanExtra(IntegrityReviewUi.FROM_REVIEW,false)
                && ShuffleSource.supports(shown);
    }
    public boolean hasLoadedOrPending(){return initialized||pendingQuery!=null;}
    public LibraryQuery activeQuery(){return pendingQuery!=null?pendingQuery:query;}
    public void onLoadError(java.util.function.Consumer<Exception> callback){loadError=callback;}

    // The first visible card in a different column can be a long way from the tap.
    // Only keep IDs and the pixel offset until the return refresh consumes this anchor.
    void rememberMasonryViewer(long id,android.view.View thumb){
        masonryViewer=null;
        if(!initialized||!grid.isMasonry()||thumb==null||thumb.getParent()!=grid
                ||!(thumb.getTag() instanceof Long tagged)||tagged!=id||!grid.isMediaVisible(id))return;
        masonryViewer=mediaPosition(id,thumb.getTop()-grid.getPaddingTop());
    }

    Position position(){
        if(grid.isMasonry()){
            if(masonryViewer!=null)return masonryViewer;
            if(!initialized&&pendingQuery!=null)return pendingPosition;
        }
        if(!initialized||grid.getChildCount()==0)return null;
        if(windowStart==0&&!grid.canScrollVertically(-1))return new Position(new long[0],0,0,0);
        long[] anchor=grid.scrollAnchor();
        if(anchor==null)return null;
        if(anchor[0]==Long.MIN_VALUE)return new Position(new long[0],0,(int)anchor[1],(int)anchor[2]);
        Position pos=mediaPosition(anchor[0],(int)anchor[1]);
        return pos==null||anchor.length<3?pos:new Position(pos.ids,pos.index,pos.prefix,pos.offset,pos.stack,(int)anchor[2]);
    }

    private Position mediaPosition(long id,int offset){
        int at=index.position(representativeId(id));
        if(at<0)return null;
        Position nearby=positionAt(at,offset);
        if(query.similarClusters())return new Position(nearby.ids,at,-1,nearby.offset,index.similarLeaders.getOrDefault(id,0L));
        int local=at-windowStart;
        long stack=local>=0&&local<baseWindow.size()?baseWindow.get(local).stackId:0;
        if(stack==0)return nearby;
        long[] ids=new long[nearby.ids.length+1];
        ids[0]=id;
        System.arraycopy(nearby.ids,0,ids,1,nearby.ids.length);
        return new Position(ids,at,-1,nearby.offset,stack);
    }

    private Position positionAt(int at,int offset){
        long[] ids=new long[Math.min(17,index.size())];
        if(query.similarClusters()){
            // Whole groups can disappear together. Fill the space from below before looking back.
            int ahead=Math.min(ids.length,index.size()-at);
            System.arraycopy(index.ids,at,ids,0,ahead);
            for(int i=ahead;i<ids.length;i++)ids[i]=index.idAt(at-1-(i-ahead));
            return new Position(ids,at,-1,offset);
        }
        int used=0;
        ids[used++]=index.idAt(at);
        for(int distance=1;used<ids.length;distance++){
            if(at+distance<index.size())ids[used++]=index.idAt(at+distance);
            if(used<ids.length&&at-distance>=0)ids[used++]=index.idAt(at-distance);
        }
        return new Position(ids,at,-1,offset);
    }

    boolean isInlineExpandAll(){return inlineExpandAll;}

    boolean hasExpandedStacks(){return sessionExpandAll||inlineExpandAll||!expandedStacks.isEmpty();}
    boolean hasStackActions(){
        if("globalSearch".equals(query.mode)&&!query.foldStacks)return index.flatMatches;
        return hasExpandedStacks()||!index.stacks.isEmpty();
    }
    boolean stackActionsReady(){return initialized&&!busy&&!forceExpanded&&query.canFoldStacks()&&hasStackActions();}
    int stackMode(){return !query.foldStacks?2:inlineExpandAll?1:expandedStacks.isEmpty()?0:-1;}
    String stackLabel(){return switch(stackMode()){case 0->"折叠";case 1->"原地展开";case 2->"平铺";default->"部分展开";};}
    private void oversizedFallback(){
        Ui.toast(activity,"命中成员超过 "+INLINE_GROUP_LIMIT+" 张，已改为平铺");
        inlineExpandAll=false;expandAllFlatStacks();
        if(stackViewChanged!=null)stackViewChanged.run();
    }

    void expandAllInlineStacks(){
        LibraryQuery scope=pendingQuery!=null?pendingQuery:query;
        if(closed||forceExpanded||!scope.canFoldStacks()||inlineExpandAll)return;
        Position anchor=pendingQuery!=null?pendingPosition:position();
        if(oversized(index)){oversizedFallback();return;}
        boolean needsReload=!query.foldStacks||!initialized||busy;
        inlineExpandAll=true;
        sessionExpandAll=false;
        inlineCollapsed.clear();
        adapter.setSelectionMode(false);
        if(needsReload){
            reload(scope,anchor);
            return;
        }

        int token=++generation;
        loadingStacks.clear();
        int covering=firstVisibleIndex()-windowStart;
        WindowSlice slice=fitInlineWindow(baseWindow,covering,covering+1,true,Set.of());
        List<Models.MediaItem> window=baseWindow.subList(slice.start(),slice.end());
        int start=windowStart+slice.start();
        Set<Long> existing=Set.copyOf(expandedStacks);
        busy=true;
        worker.execute(()->{
            try{
                Map<Long,List<Models.MediaItem>> members=loadInlineWindow(window,existing,Set.of(),scope);
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    if(inlineExpandAll){
                        long[] scroll=grid.scrollAnchor();
                        windowStart=start;windowEnd=start+window.size();
                        installAutoWindow(window,members,false);
                        grid.restoreAnchor(scroll);
                        changed.accept(total);
                    }
                    busy=false;
                    requestSeek();
                });
            }catch(Exception error){
                activity.runOnUiThread(()->{if(current(token))inlineExpandAll=false;});
                failed(token,error);
            }
        });
    }

    void expandAllFlatStacks(){
        LibraryQuery scope=pendingQuery!=null?pendingQuery:query;
        if(closed||forceExpanded||!scope.canFoldStacks()||sessionExpandAll)return;
        Position anchor=pendingQuery!=null?pendingPosition:position();
        sessionExpandAll=true;
        inlineExpandAll=false;
        adapter.setSelectionMode(false);
        reload(scope,anchor);
    }

    void collapseAllStacks(){
        boolean reloadFolded=sessionExpandAll||pendingQuery!=null;
        boolean expanded=hasExpandedStacks();
        sessionExpandAll=false;
        inlineExpandAll=false;
        if(reloadFolded){
            LibraryQuery scope=pendingQuery!=null?pendingQuery:query;
            Position anchor=pendingQuery!=null?pendingPosition:position();
            adapter.setSelectionMode(false);
            clearInline();
            reload(scope,anchor);
        }else if(expanded){
            long[] anchor=inlineAnchor();
            clearInline();
            renderInline(anchor);
        }
    }

    private void clearInline(){
        if(query.foldStacks)adapter.getSelected().removeIf(id->index.position(id)<0);
        expandedStacks.clear();
        expandedMembers.clear();
        expandedCovers.clear();
        inlineCollapsed.clear();
        selectedInlineCovers.clear();
        adapter.selected.resetInlineRanks();
        loadingStacks.clear();
        expandedOrder=null;
        adapter.selected.setExpandedStacks(expandedStacks);
    }

    private long[] inlineAnchor(){
        long[] anchor=grid.scrollAnchor();
        if(anchor!=null)anchor[0]=representativeId(anchor[0]);
        return anchor;
    }

    // A custom stack order can place the cover last. Keep the tapped card under
    // the finger unless the user has scrolled it out while the members were loading.
    private long[] stackAnchor(long cover){
        if(grid.isMasonry()&&grid.isMediaVisible(cover)){
            android.view.View tile=grid.findViewWithTag(cover);
            if(tile!=null&&tile.getParent()==grid)
                return new long[]{cover,tile.getTop()-grid.getPaddingTop()};
        }
        return grid.scrollAnchor();
    }

    void toggleStackExpand(Models.MediaItem cover){
        long stack=cover.stackId;
        if(expandedStacks.contains(stack)){collapseStack(stack);return;}
        if(!initialized||closed||!query.foldStacks||cover.stackVisibleCount<2||!loadingStacks.add(stack))return;
        int token=generation;
        LibraryQuery source=LibraryQuery.parse(query.json());
        if(cover.stackVisibleCount>INLINE_GROUP_LIMIT){
            loadingStacks.remove(stack);
            LibraryQuery detail=source.stackPage(stack);
            activity.startActivity(new android.content.Intent(activity,GalleryActivity.class)
                    .putExtra("query",detail.json()).putExtra("title","堆叠命中 · "+cover.stackVisibleCount+" 张")
                    .putExtra("stackPage",true));
            return;
        }
        TaskUi.interactionWorker.execute(()->{
            List<Models.MediaItem> members;
            try{
                members=new StackRepository(db).expandedGroups(List.of(stack),source).getOrDefault(stack,List.of());
            }catch(Exception failure){
                activity.runOnUiThread(()->{
                    if(token==generation&&!closed){
                        loadingStacks.remove(stack);
                        Ui.toast(activity,SidecarManager.message(failure));
                    }
                });
                return;
            }
            activity.runOnUiThread(()->{
                if(closed||token!=generation||!loadingStacks.remove(stack)||members.size()<2)return;
                if(inlineExpandAll&&baseWindow.stream().noneMatch(item->item.id==cover.id))return;
                long[] anchor=stackAnchor(cover.id);
                inlineCollapsed.remove(stack);
                expandedMembers.put(stack,members);
                expandedCovers.put(stack,cover.id);
                expandedStacks.add(stack);
                renderInline(anchor);
            });
        });
    }

    private void collapseStack(long stack){
        if(!expandedStacks.remove(stack))return;
        if(inlineExpandAll)inlineCollapsed.add(stack);
        selectedInlineCovers.remove(stack);
        long cover=expandedCovers.remove(stack);
        long[] anchor=stackAnchor(cover);
        if(anchor!=null&&expandedOrder!=null
                &&expandedMembers.get(stack).stream().anyMatch(m->m.id==anchor[0]))
            anchor[0]=representativeId(anchor[0]);
        for(Models.MediaItem member:expandedMembers.remove(stack))
            if(member.id!=cover)adapter.getSelected().remove(member.id);
        renderInline(anchor);
    }

    private Map<Long,List<Models.MediaItem>> loadInlineWindow(List<Models.MediaItem> window,
                    Set<Long> alreadyLoaded,Set<Long> excluded,LibraryQuery scope){
        Set<Long> needed=new LinkedHashSet<>();
        for(Models.MediaItem item:window)
            if(item.stackVisibleCount>=2&&!alreadyLoaded.contains(item.stackId)&&!excluded.contains(item.stackId))
                needed.add(item.stackId);
        return new StackRepository(db).expandedGroups(needed,scope);
    }

    private void collectInlineCovers(List<Models.MediaItem> window){
        for(Models.MediaItem item:window){
            if(inlineCollapsed.contains(item.stackId))continue;
            List<Models.MediaItem> group=expandedMembers.get(item.stackId);
            if(group==null)continue;
            for(Models.MediaItem member:group){
                if(member.id==item.id){
                    expandedCovers.put(item.stackId,item.id);
                    expandedStacks.add(item.stackId);
                    break;
                }
            }
        }
    }

    private void applyInlineWindow(List<Models.MediaItem> window,Map<Long,List<Models.MediaItem>> members,boolean replace){
        if(!adapter.getSelected().isEmpty())for(var cover:expandedCovers.entrySet())
            if(adapter.getSelected().contains(cover.getValue()))selectedInlineCovers.put(cover.getKey(),cover.getValue());
        if(expandedOrder!=null && !adapter.getSelected().isEmpty())
            expandedOrder.rememberLeaving(index,windowStart,windowEnd,adapter.selected);
        if(replace)expandedMembers.clear();
        expandedMembers.putAll(members);
        expandedCovers.clear();
        expandedStacks.clear();
        collectInlineCovers(window);
        expandedMembers.keySet().retainAll(expandedCovers.keySet());
        updateInlineOrder();
    }

    private void updateInlineOrder(){
        expandedOrder=expandedStacks.isEmpty()?null:new InlineStackOrder(index,expandedMembers,expandedCovers);
        selectedInlineCovers.entrySet().removeIf(entry->{
            StackSelection.Card card=index.stacks.get(entry.getValue());
            return !adapter.getSelected().contains(entry.getValue())||card==null||card.stack()!=entry.getKey();
        });
        Set<Long> individual=new HashSet<>(expandedStacks);
        individual.addAll(selectedInlineCovers.keySet());
        adapter.selected.setExpandedStacks(individual);
    }

    private void renderInline(long[] anchor){
        if(inlineExpandAll&&!baseWindow.isEmpty()){
            int first=firstVisibleIndex()-windowStart;
            int last=grid.lastMediaPosition()>=0?absolutePosition(grid.lastMediaPosition())-windowStart:first;
            WindowSlice slice=fitInlineWindow(baseWindow,first,last+1,true,item->loadedInlineSize(item,expandedMembers));
            List<Models.MediaItem> window=List.copyOf(baseWindow.subList(slice.start(),slice.end()));
            windowStart+=slice.start();windowEnd=windowStart+window.size();
            installAutoWindow(window,Map.of(),false);
        }else{
            updateInlineOrder();
            installWindow(baseWindow);
        }
        if(adapter.isSelectionMode()&&adapter.getSelected().isEmpty()&&!managingSearch())adapter.setSelectionMode(false);
        grid.restoreAnchor(anchor);
        changed.accept(total);
    }

    private void installAutoWindow(List<Models.MediaItem> window,Map<Long,List<Models.MediaItem>> members,boolean replace){
        applyInlineWindow(window,members,replace);
        installWindow(window);
    }

    private List<Models.MediaItem> inlineItems(List<Models.MediaItem> window){
        List<Models.MediaItem> display=new ArrayList<>();
        for(Models.MediaItem cover:window){
            List<Models.MediaItem> members=expandedMembers.get(cover.stackId);
            if(members==null)display.add(cover);
            else for(Models.MediaItem member:members)display.add(member.id==cover.id?cover:member);
        }
        return display;
    }

    private void installWindow(List<Models.MediaItem> window){
        baseWindow=window;
        lastPrefetchStart=lastPrefetchEnd=-1;
        // Stage prefix visibility with the new rows. Publishing the old rows first would
        // rebind the grid twice when crossing the first window boundary.
        boolean folded=expandedStacks.isEmpty();
        grid.setInlineWindow(folded?null:window,folded?Map.of():expandedMembers,windowStart==0);
        adapter.replaceWindow(folded?window:inlineItems(window));
    }

    private record WindowSlice(int start,int end) {}

    private static int inlineSize(Models.MediaItem item,Set<Long> collapsed){
        return item.stackVisibleCount>=2&&!collapsed.contains(item.stackId)?item.stackVisibleCount:1;
    }

    private int loadedInlineSize(Models.MediaItem item,Map<Long,List<Models.MediaItem>> members){
        if(inlineCollapsed.contains(item.stackId))return 1;
        List<Models.MediaItem> group=members.get(item.stackId);
        if(group==null)group=expandedMembers.get(item.stackId);
        return group==null?1:group.size();
    }

    private static WindowSlice fitInlineWindow(List<Models.MediaItem> items,int keepStart,int keepEnd,
                                                boolean preferHead,Set<Long> collapsed){
        return fitInlineWindow(items,keepStart,keepEnd,preferHead,item->inlineSize(item,collapsed));
    }

    /** Trim whole cards while keeping the current viewport and a path to the incoming page. */
    private static WindowSlice fitInlineWindow(List<Models.MediaItem> items,int keepStart,int keepEnd,
                                                boolean preferHead,ToIntFunction<Models.MediaItem> displaySize){
        return fitRange(0,items.size(),keepStart,keepEnd,preferHead,i->displaySize.applyAsInt(items.get(i)));
    }

    // Size the window before reading any thumbnail metadata. A long seek can discard
    // hundreds of representatives when just a few large stacks fill the display.
    private static WindowSlice inlineRange(ScrollIndex source,int start,int end,int target,Set<Long> collapsed){
        return fitRange(start,end,target,target+1,true,i->{
            StackSelection.Card card=source.stacks.get(source.idAt(i));
            return card==null||collapsed.contains(card.stack())?1:card.count();
        });
    }

    private static WindowSlice fitRange(int start,int end,int keepStart,int keepEnd,boolean preferHead,
                                        java.util.function.IntUnaryOperator displaySize){
        if(end<=start)return new WindowSlice(start,start);
        keepStart=Math.max(start,Math.min(keepStart,end-1));
        keepEnd=Math.max(keepStart+1,Math.min(keepEnd,end));
        long size=0;
        for(int i=start;i<end;i++)size+=displaySize.applyAsInt(i);
        while(size>MAX_INLINE_DISPLAY||end-start>WINDOW){
            boolean canDropHead=start<keepStart,canDropTail=end>keepEnd;
            if(canDropHead&&(preferHead||!canDropTail))size-=displaySize.applyAsInt(start++);
            else if(canDropTail)size-=displaySize.applyAsInt(--end);
            else break; // Keep the viewport and intervening stacks whole.
        }
        return new WindowSlice(start,end);
    }

    private Position foldedAnchor(ScrollIndex loaded,Position position){
        if(position==null||position.stack==0||!loaded.stackSizes.containsKey(position.stack))return position;
        for(var entry:loaded.stacks.entrySet()){
            if(entry.getValue().stack()!=position.stack)continue;
            long[] ids=Arrays.copyOf(position.ids,position.ids.length+1);
            System.arraycopy(ids,0,ids,1,position.ids.length);
            ids[0]=entry.getKey();
            return new Position(ids,position.index,position.prefix,position.offset,position.stack,position.height);
        }
        return position;
    }

    private void reload(LibraryQuery source,Position position){
        reload(source,position,2,true);
    }

    private void reload(LibraryQuery source,Position position,int interruptRetries,boolean allowPreview){
        masonryViewer=null;
        grid.removeOnLayoutChangeListener(recheckEdges);
        final boolean measuring="benchmark".equals(BuildConfig.BUILD_TYPE);
        final long started=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
        int token=++generation;
        boolean hadInline=!expandedStacks.isEmpty();
        LibraryQuery spec=LibraryQuery.parse(source.json());
        spec.checkMediaGrants=restrictedGallery&&spec.ordinaryGallery();
        if(recheckAccess){
            recheckAccess=false;
            if(spec.checkMediaGrants&&adapter.getCount()!=0){
                // Keep only IDs for revalidation. No cached thumbnails or actions during the read.
                if(!adapter.getSelected().isEmpty())
                    pendingSelection=adapter.getSelected().stream().mapToLong(Long::longValue).toArray();
                resetWindow(spec);
                hadInline=false;
            }
        }
        boolean live="globalSearch".equals(spec.mode)&&spec.rule.startsWith("live:");
        if(searchSignal!=null)searchSignal.cancel();
        boolean protectedSelection=FeatureSearch.fixed(spec);
        final android.os.CancellationSignal grants=protectedSelection
                ?(searchSignal=new android.os.CancellationSignal()):null;
        if(live||spec.checkMediaGrants||"smart".equals(spec.mode)||LibraryInsights.MODE.equals(spec.mode)){
            searchSignal=spec.searchSignal=new android.os.CancellationSignal();
        }
        // A second gallery may have changed the shared preference while this one
        // was paused. A local safety fallback must survive an ordinary refresh.
        if(albumRuleChanged || lastPreference!=null && lastPreference!=preference())
            initialStackView(spec,false);
        spec.foldStacks=!forceExpanded&&spec.canFoldStacks()&&!sessionExpandAll;
        boolean sameQuery=spec.json().equals(query.json())||("globalSearch".equals(spec.mode)
                &&spec.rule.equals(query.rule)&&spec.filename.equals(query.filename)&&!live);
        boolean allInline=inlineExpandAll&&spec.foldStacks;
        Set<Long> collapsed=allInline?Set.copyOf(inlineCollapsed):Set.of();
        Set<Long> restore=!allInline&&spec.foldStacks&&sameQuery?Set.copyOf(expandedStacks):Set.of();
        Set<Long> picked=allInline&&sameQuery?Set.copyOf(adapter.getSelected()):Set.of();
        long[] small=pendingSelection;
        String savedSelection=pendingSelectionToken;
        if(!allInline&&restore.isEmpty()){
            clearInline();
            if(hadInline)installWindow(baseWindow);
        }else loadingStacks.clear();
        worker.getQueue().clear();
        pendingSeek=-1;
        pendingSmoothSeek=false;
        pendingSmoothFrom=-1;
        lastScrollFirst=-1;lastPrefetchStart=-1;lastPrefetchEnd=-1;
        fastScroll.reset();
        busy=true;initialized=false;
        pendingQuery=spec;
        pendingPosition=position;
        int previewSize=live?Math.max(48,Math.min(96,grid.estimatedColumns()*18)):PAGE;
        boolean lead=allowPreview&&live&&position==null&&firstSearchPage!=null;
        Runnable resume=lead&&deferSearchIndex!=null?()->{
                    if(current(token))reload(spec,null,interruptRetries,false);
        }:null;
        int previousStart=windowStart;
        String previousRun=similarRun.isEmpty()?restoringRun:similarRun;
        String prevToken=selectionToken;
        long prevHash=selectionHash;
        int prevCount=selectionCount;
        worker.execute(()->{
            // The exact index may be expensive. Yield CPU to direct taps and visible thumbnails,
            // then restore this serial worker for the next interactive request.
            Thread thread=Thread.currentThread();
            int priority=thread.getPriority();
            boolean background=live&&!allowPreview&&priority>Thread.NORM_PRIORITY-2;
            try{
                if(background)thread.setPriority(Thread.NORM_PRIORITY-2);
                Set<Long> reselect=new LinkedHashSet<>();
                if(small!=null)for(long id:small)reselect.add(id);
                if(savedSelection!=null){
                    try{for(long id:SelectionStore.readArray(activity,savedSelection))reselect.add(id);}
                    catch(java.io.IOException error){
                        activity.runOnUiThread(()->{if(current(token))Ui.toast(activity,"选择记录已失效，请重新选择");});
                    }
                }
                if(protectedSelection)FeatureSearch.prune(db,spec.rule,grants);
                for(int attempt=0;attempt<2;attempt++){
                    if(!"globalSearch".equals(spec.mode)&&spec.foldStacks)new StackRepository(db).reconcile();
                    String run=spec.similarClusters()?android.database.DatabaseUtils.stringForQuery(
                            db.getReadableDatabase(),"SELECT COALESCE("+ImageSearchIndex.SIMILAR_RUN+",'')",null):"";
                    long beforeIndex=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                    ScrollIndex loaded=readIndex(spec,token,lead?previewSize:0,resume);
                    if(loaded==null||token!=generation)return;
                    long afterIndex=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                    if(allInline&&oversized(loaded)){
                        activity.runOnUiThread(()->{if(current(token))oversizedFallback();});
                        return;
                    }
                    int count=loaded.size();
                    Position anchor=spec.similarClusters()?similarAnchor(loaded,position,run,previousRun):foldedAnchor(loaded,position);
                    int location=anchor==null?0:anchor.locate(loaded,count);
                    int pageStart=location<PAGE&&(anchor==null||previousStart==0||anchor.prefix()>=0)?0:seekStart(location,count);
                    int pageEnd=Math.min(count,pageStart+(position==null?(live?previewSize:PAGE):PAGE*2));
                    WindowSlice slice=allInline?inlineRange(loaded,pageStart,pageEnd,location,collapsed)
                            :new WindowSlice(pageStart,pageEnd);
                    int start=slice.start(),end=slice.end();
                    List<Models.MediaItem> page=readPage(spec,loaded,start,end,null);
                    if(token!=generation)return;
                    if(page.size()!=end-start)continue;
                    Map<Long,Long> covers=new HashMap<>();
                    if(!restore.isEmpty())for(var entry:loaded.stacks.entrySet()){
                        long stack=entry.getValue().stack();
                        if(restore.contains(stack)&&entry.getValue().count()<=INLINE_GROUP_LIMIT)covers.put(stack,entry.getKey());
                    }
                    StackRepository stacks=new StackRepository(db);
                    Map<Long,List<Models.MediaItem>> members=allInline?loadInlineWindow(page,Set.of(),collapsed,spec)
                            :stacks.expandedGroups(covers.keySet(),spec);
                    List<Long> missingPicks=new ArrayList<>();
                    for(long id:picked)if(loaded.position(id)<0)missingPicks.add(id);
                    if(allInline)for(long id:reselect)if(loaded.position(id)<0)missingPicks.add(id);
                    Set<Long> retainedPicks=new HashSet<>();
                    if(!missingPicks.isEmpty())for(Models.MediaItem item:stacks.selected(missingPicks,spec))
                        if(item.stackId>0)retainedPicks.add(item.id);
                    Map<String,Integer> sectionTotals;
                    if(loaded.sectionCounts!=null)sectionTotals=loaded.sectionCounts;
                    else sectionTotals=loaded.isEmpty()?Map.of():MediaSections.counts(db,spec);
                    if(token!=generation)return;
                    if(spec.feature!=null)spec.feature.check();
                    if(spec.searchSignal!=null&&!java.util.Objects.equals(loaded.browseRevision,BrowseIndexCache.revision(db)))continue;
                    long beforeSave=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                    String saved=live?null:(prevToken!=null&&count==prevCount&&loaded.idsHash==prevHash)
                            ?prevToken:SelectionStore.save(activity,loaded.ids,loaded.size);
                    long afterSave=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                    final int limit=end;
                    final int fallback=location;
                    activity.runOnUiThread(()->{
                        if(!current(token))return;
                        long entered=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                        pendingQuery=null;pendingPosition=null;
                        similarRun=run;
                        restoringPosition=null;
                        restoringRun="";
                        query=spec;index=loaded;selectionToken=saved;selectionHash=loaded.idsHash;selectionCount=count;total=count;
                        windowStart=start;windowEnd=limit;
                        dateLabel=dateFormat(spec);
                        long formatted=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                        grid.prepareWindow(spec,sectionTotals,start==0);
                        pendingSelection=null;pendingSelectionToken=null;
                        adapter.selected.use(loaded.stacks);
                        if(!reselect.isEmpty())adapter.getSelected().addAll(reselect);
                        if(allInline)applyInlineWindow(page,members,true);
                        else{
                            expandedCovers.clear();
                            expandedMembers.clear();
                            expandedStacks.clear();
                            for(var entry:members.entrySet()){
                                long stack=entry.getKey();
                                expandedMembers.put(stack,entry.getValue());
                                expandedCovers.put(stack,covers.get(stack));
                                expandedStacks.add(stack);
                            }
                            updateInlineOrder();
                        }
                        boolean removed=adapter.getSelected().removeIf(id->displayOrder().position(id)<0&&!retainedPicks.contains(id));
                        if(removed&&managingSearch())Ui.toast(activity,"已更新选区，部分图片已不可用或已折叠");
                        if(adapter.getSelected().isEmpty()){
                            boolean keep=count>0&&managingSearch()&&(adapter.isSelectionMode()||small!=null);
                            adapter.setSelectionMode(keep);
                        }else if(!reselect.isEmpty())adapter.setSelectionMode(true);
                        long prepared=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                        installWindow(page);
                        long installed=measuring?android.os.SystemClock.elapsedRealtimeNanos():0L;
                        if(anchor!=null&&anchor.prefix()>=0&&grid.hasPrefix())
                            grid.restoreAnchor(new long[]{Long.MIN_VALUE,anchor.prefix(),anchor.offset()});
                        else if(anchor!=null&&anchor.ids().length>0&&!page.isEmpty()){
                            long oldTop=position!=null&&position.ids().length>0
                                    ?position.ids()[0]:anchor.ids()[0];
                            long top=expandedOrder!=null&&expandedOrder.representative(oldTop)==loaded.idAt(fallback)
                                    &&expandedOrder.position(oldTop)>=0?oldTop:loaded.idAt(fallback);
                            grid.restoreMediaAnchor(top,anchor.offset(),anchor.height());
                        }
                        else if(grid.hasPrefix()||!page.isEmpty())grid.setSelectionFromTop(0,0);
                        firstSearchRevision=null;
                        busy=false;initialized=true;queryFailed=false;
                        changed.accept(total);
                        if(measuring)android.util.Log.i("ShelfBench","cards="+count
                                +" prepareUs="+(beforeIndex-started)/1000
                                +" indexUs="+(afterIndex-beforeIndex)/1000
                                +" pageUs="+(beforeSave-afterIndex)/1000
                                +" selectionUs="+(afterSave-beforeSave)/1000
                                +" dispatchUs="+(android.os.SystemClock.elapsedRealtimeNanos()-afterSave)/1000
                                +" queueUs="+(entered-afterSave)/1000
                                +" formatUs="+(formatted-entered)/1000
                                +" prepareGridUs="+(prepared-formatted)/1000
                                +" installUs="+(installed-prepared)/1000
                                +" notifyUs="+(android.os.SystemClock.elapsedRealtimeNanos()-installed)/1000);
                    });
                    return;
                }
                throw new IllegalStateException("图库正在更新，请稍后刷新");
            }catch(Exception error){
                // During recreation SQLite can interrupt a new read while the previous
                // window is closing. Never revive a cancelled or superseded request.
                boolean interrupted=error instanceof android.os.OperationCanceledException
                        ||String.valueOf(error.getMessage()).contains("SQLITE_INTERRUPT");
                if(interruptRetries>0&&interrupted&&spec.searchSignal!=null&&!spec.searchSignal.isCanceled()){
                    // The recreated window can race the previous cursor's final interrupt. Yield
                    // on this read worker, and check the request again before resubmitting it.
                    android.os.SystemClock.sleep(interruptRetries==2?12:32);
                    activity.runOnUiThread(()->{
                        if(current(token)&&!spec.searchSignal.isCanceled())
                            reload(spec,position,interruptRetries-1,allowPreview);
                    });
                }else failed(token,error);
            }finally{
                if(background)thread.setPriority(priority);
            }
        });
    }

    public Map<Long,Integer> selectedSimilarGroups(){
        Map<Long,Integer> groups=new java.util.LinkedHashMap<>();
        for(long id:adapter.getSelected()){
            Long leader=index.similarLeaders.get(id);
            if(leader!=null)groups.merge(leader,1,Integer::sum);
        }
        return groups;
    }

    private boolean postSearchPrefix(LibraryQuery spec,int token,String revision,long[] ids,
                                     Map<Long,StackSelection.Card> cards,Runnable resume){
        if(token!=generation||revision==null)return false;
        ScrollIndex prefix=new ScrollIndex(ids,ids.length,new LongIntMap(ids.length),
                0,new long[0],null,null,null,null,0,null,0);
        prefix.stacks=cards;prefix.browseRevision=revision;
        var page=readPageByIds(spec,prefix,0,ids.length);
        if(page.size()!=ids.length||!revision.equals(BrowseIndexCache.revision(db)))return false;
        activity.runOnUiThread(()->{
            if(!current(token)||initialized||firstSearchPage==null)return;
            firstSearchRevision=revision;
            firstSearchPage.accept(page);
            if(resume!=null&&current(token))deferSearchIndex.accept(resume);
        });
        return true;
    }

    private ScrollIndex readIndex(LibraryQuery spec,int token,int firstPage,Runnable resume){
        boolean numericSort;
        String selectCols;
        boolean keysetName="name".equals(spec.sort)&&spec.supportsKeyset();
        if(MediaSections.chronological(spec.sort)){
            selectCols="m.id,"+(spec.similarClusters()?"rep.date_modified":MediaSections.expression(spec.sort));
            numericSort=true;
        }else switch(spec.sort){
            case "rating":selectCols=spec.similarClusters()?"m.id,rep.rating":"m.id,m.rating";numericSort=true;break;
            case "size":selectCols=spec.similarClusters()?"m.id,rep.size":"m.id,m.size";numericSort=true;break;
            default:
                selectCols=keysetName?"m.id,m.sort_name":"m.id";
                numericSort=false;
                break;
        }
        boolean benchmark="benchmark".equals(BuildConfig.BUILD_TYPE);
        long begin=benchmark?android.os.SystemClock.elapsedRealtimeNanos():0L;
        boolean indexedStacks=spec.folds(db);
        String revision=indexedStacks||spec.searchSignal!=null||"globalSearch".equals(spec.mode)?BrowseIndexCache.revision(db):null;
        ScrollIndex cached=BrowseIndexCache.get(db,spec,revision);
        if(cached!=null)return cached;
        if(searchProgress!=null&&spec.searchSignal!=null)
            spec.featureProgress=message->activity.runOnUiThread(()->{
                if(current(token)&&!initialized&&searchProgress!=null)searchProgress.accept(message);
            });
        SmartRule.Sql scope=spec.indexScope(db,firstPage>0);
        if(token!=generation)return null;
        if(scope instanceof SearchPrefix plan) {
            SearchPrefix.Page lead=plan.read(db,spec,indexedStacks,firstPage);
            if(token!=generation)return null;
            if(lead!=null&&postSearchPrefix(spec,token,revision,lead.ids(),lead.cards(),resume)){
                // The short probe is closed. No cursor, lock or sleeping worker survives the delay.
                if(resume!=null)return null;
                firstPage=0;
            }
        }
        LibraryQuery.Browse source=spec.indexBrowse(scope,indexedStacks);
        if(token!=generation)return null;
        Map<Long,StackSelection.Card> stackCards=indexedStacks?new HashMap<>():Map.of();
        Map<Long,Integer> stackSizes=indexedStacks?new HashMap<>():Map.of();
        boolean grouped=!"none".equals(spec.grouping)&&MediaSections.supported(spec.sort);
        boolean calendar=MediaSections.chronological(spec.sort)&&!spec.similarClusters();
        boolean dateGroups=calendar&&grouped&&(spec.canFoldStacks()||LibraryInsights.MODE.equals(spec.mode));
        MediaSections.DateCounts dates=calendar
                ?new MediaSections.DateCounts(spec.grouping,java.time.ZoneId.systemDefault(),true):null;
        boolean collectSections=(indexedStacks||spec.searchSignal!=null)&&grouped&&!dateGroups;
        Map<String,Integer> sectionCounts=collectSections?new HashMap<>():Map.of();
        boolean checkFlat=!spec.foldStacks&&"globalSearch".equals(spec.mode);
        Set<Long> seenStacks=checkFlat?new HashSet<>():null;
        boolean flatMatches=false;
        if(indexedStacks)selectCols+=",m.stack_id,cards.visible_count";
        else if(checkFlat)selectCols+=",m.stack_id";
        if(collectSections)selectCols+=","+MediaSections.groupKeySql(spec);
        boolean similar=spec.similarClusters();
        Map<Long,Long> leaders=similar?new HashMap<>():Map.of();
        Map<Long,Integer> groupSizes=similar?new HashMap<>():Map.of();
        if(similar)selectCols+=",g.leader";
        long[] ids;
        LongIntMap positions;
        long[] anchorIds;
        long[] anchorNumeric;
        String[] anchorSortText;
        boolean[] anchorCursorValid;
        int n=0;
        int anchorCount=0;
        long lastNumeric=0L;
        long lastId=0L;
        long hash=0xcbf29ce484222325L;
        String sql=spec.orderedIndexSql(scope,source,selectCols);
        long beforeRead=benchmark?android.os.SystemClock.elapsedRealtimeNanos():0L;
        try(IndexWindow scan=IndexWindow.open(db,sql,source.args().toArray(new String[0]),spec.searchSignal)){
            CursorRows rows=new CursorRows(scan.rows);
            long afterRead=benchmark?android.os.SystemClock.elapsedRealtimeNanos():0L;
            int expected=Math.max(16,rows.count);
            int sectionColumn=scan.rows.getColumnCount()-1;
            int countColumn=collectSections?sectionColumn-1:sectionColumn;
            int expectedAnchors=Math.max(4,((expected-1)>>>ANCHOR_SHIFT)+1);
            ids=new long[expected];
            positions=new LongIntMap(expected);
            anchorIds=new long[expectedAnchors];
            anchorNumeric=numericSort?new long[expectedAnchors]:null;
            anchorSortText=keysetName?new String[expectedAnchors]:null;
            anchorCursorValid=(numericSort||keysetName)?new boolean[expectedAnchors]:null;
            while(rows.moveToNext()){
                if((n&127)==0&&token!=generation)return null;
                long id=rows.getLong(0);
                if(checkFlat&&!flatMatches){
                    long stack=rows.getLong(countColumn);
                    flatMatches=stack>0&&!seenStacks.add(stack);
                }
                if(indexedStacks){
                    int size=rows.getInt(countColumn);
                    if(size>1){
                        long stack=rows.getLong(countColumn-1);
                        stackCards.put(id,new StackSelection.Card(stack,size));
                        stackSizes.put(stack,size);
                    }
                }
                if(collectSections){
                    String key=rows.isNull(sectionColumn)?"":rows.getString(sectionColumn);
                    if("name".equals(spec.sort)&&!spec.similarClusters())key=MediaSections.prefixKey(key);
                    sectionCounts.merge(key,1,Integer::sum);
                }
                if(n==ids.length){
                    int grow=ids.length+(ids.length>>1)+16;
                    ids=Arrays.copyOf(ids,grow);
                }
                if(similar){
                    long leader=rows.getLong(sectionColumn);
                    leaders.put(id,leader);
                    groupSizes.merge(leader,1,Integer::sum);
                }
                ids[n]=id;
                positions.put(id,n);
                // Unsupported or sparse scopes reuse the full ordered cursor for their preview.
                if(firstPage>0&&n+1==firstPage&&expected>PAGE*4)
                    postSearchPrefix(spec,token,revision,Arrays.copyOf(ids,firstPage),stackCards,null);
                hash=(hash^id)*0x100000001b3L;
                lastId=id;
                if(numericSort){
                    boolean isNull=rows.isNull(1);
                    long val=isNull?0L:rows.getLong(1);
                    if(dates!=null)dates.add(val);
                    lastNumeric=val;
                    if((n&ANCHOR_MASK)==0){
                        if(anchorCount==anchorIds.length){
                            int grow=anchorIds.length+(anchorIds.length>>1)+4;
                            anchorIds=Arrays.copyOf(anchorIds,grow);
                            anchorNumeric=Arrays.copyOf(anchorNumeric,grow);
                            anchorCursorValid=Arrays.copyOf(anchorCursorValid,grow);
                        }
                        anchorIds[anchorCount]=id;
                        anchorNumeric[anchorCount]=val;
                        anchorCursorValid[anchorCount]=!isNull;
                        anchorCount++;
                    }
                }else if((n&ANCHOR_MASK)==0){
                    if(anchorCount==anchorIds.length){
                        int grow=anchorIds.length+(anchorIds.length>>1)+4;
                        anchorIds=Arrays.copyOf(anchorIds,grow);
                        if(keysetName){
                            anchorSortText=Arrays.copyOf(anchorSortText,grow);
                            anchorCursorValid=Arrays.copyOf(anchorCursorValid,grow);
                        }
                    }
                    anchorIds[anchorCount]=id;
                    if(keysetName){
                        String sortText=rows.isNull(1)?null:rows.getString(1);
                        anchorSortText[anchorCount]=sortText;
                        anchorCursorValid[anchorCount]=sortText!=null;
                    }
                    anchorCount++;
                }
                n++;
            }
            if(benchmark)android.util.Log.i("ShelfBench","ordered="+n+" window="+rows.singleWindow()
                    +" planUs="+(beforeRead-begin)/1000+" sqlUs="+(afterRead-beforeRead)/1000
                    +" parseUs="+(android.os.SystemClock.elapsedRealtimeNanos()-afterRead)/1000);
        }
        // A zero-match smart album still needs its own revision for the post-read check.
        if(n==0&&revision==null)return ScrollIndex.EMPTY;
        if(anchorIds.length!=anchorCount)anchorIds=Arrays.copyOf(anchorIds,anchorCount);
        if(anchorNumeric!=null&&anchorNumeric.length!=anchorCount)anchorNumeric=Arrays.copyOf(anchorNumeric,anchorCount);
        if(anchorSortText!=null&&anchorSortText.length!=anchorCount)anchorSortText=Arrays.copyOf(anchorSortText,anchorCount);
        if(anchorCursorValid!=null&&anchorCursorValid.length!=anchorCount)anchorCursorValid=Arrays.copyOf(anchorCursorValid,anchorCount);

        String[] anchorText=null;
        String lastText=null;
        if(!numericSort&&n>0){
            anchorText=new String[anchorCount];
            lastText=hydrateSampledTextLabels(spec,anchorIds,anchorCount,lastId,anchorText,token);
            if(token!=generation)return null;
        }
        ScrollIndex result=new ScrollIndex(ids,n,positions,anchorCount,anchorIds,anchorNumeric,anchorText,
                anchorSortText,anchorCursorValid,lastNumeric,lastText,hash);
        result.browseRevision=revision;
        if(dates!=null)result.dateRuns=dates.runs;
        if(dateGroups)result.sectionCounts=dates.finish();
        else if(indexedStacks||similar||spec.searchSignal!=null)result.sectionCounts=sectionCounts;
        result.stacks=stackCards;
        result.stackSizes=stackSizes;
        result.flatMatches=flatMatches;
        for(int size:stackSizes.values())result.stackExtras+=size-1;
        result.similarLeaders=leaders;
        if(similar&&!"none".equals(spec.grouping)){
            Map<String,Integer> sections=new HashMap<>();
            groupSizes.forEach((leader,size)->sections.put(Long.toString(leader),size));
            result.sectionCounts=sections;
        }
        if(token==generation)BrowseIndexCache.put(db,spec,revision,result);
        return result;
    }

    /** Hydrates text labels for only the ~N/256 sampled anchors + final row instead of all N rows. */
    private String hydrateSampledTextLabels(LibraryQuery spec,long[] anchorIds,int anchorCount,
                                            long lastId,String[] outAnchorText,int token){
        boolean pathSort="path".equals(spec.sort);
        boolean includeLast=anchorCount==0||anchorIds[anchorCount-1]!=lastId;
        int totalUnique=anchorCount+(includeLast?1:0);
        long[] fetchIds=new long[totalUnique];
        System.arraycopy(anchorIds,0,fetchIds,0,anchorCount);
        if(includeLast)fetchIds[anchorCount]=lastId;

        Map<Long,String> labels=new HashMap<>(totalUnique*2);
        String cols=pathSort?"id,path,volume,relative_path,name":"id,name";
        for(int offset=0;offset<totalUnique;offset+=400){
            if(token!=generation)return null;
            int stop=Math.min(totalUnique,offset+400);
            String[] args=new String[stop-offset];
            for(int i=offset;i<stop;i++)args[i-offset]=Long.toString(fetchIds[i]);
            try(Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT "+cols+" FROM media WHERE id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(c.moveToNext()){
                    long id=c.getLong(0);
                    String label=c.getString(1);
                    if(pathSort&&(label==null||label.isEmpty())&&!c.isNull(2)&&!c.isNull(4)){
                        label=StoragePaths.media(c.getString(2),c.getString(3),c.getString(4));
                    }
                    labels.put(id,label);
                }
            }
        }
        for(int i=0;i<anchorCount;i++){
            outAnchorText[i]=labels.get(anchorIds[i]);
        }
        return labels.get(lastId);
    }

    private List<Models.MediaItem> readPage(LibraryQuery spec,ScrollIndex source,int start,int end,
                                            LibraryQuery.PageCursor directAfter){
        int count=end-start;
        if(count<=0)return Collections.emptyList();
        // Folded order and badge sizes already belong to this scroll index. Hydrate
        // only the requested IDs instead of folding the entire library per page.
        if(source.browseRevision!=null){
            List<Models.MediaItem> page=readPageByIds(spec,source,start,end);
            // A cover, membership or filter may have changed while the indexed IDs were
            // still readable. Signal the same anchored reload as a mismatched keyset.
            if(!source.browseRevision.equals(BrowseIndexCache.revision(db)))
                return Collections.emptyList();
            return page;
        }
        if(spec.supportsKeyset()){
            List<Models.MediaItem> keysetPage=null;
            if(directAfter!=null){
                keysetPage=spec.pageAfter(db,directAfter,count,0);
            }else if(start==0){
                keysetPage=spec.pageAfter(db,null,count,0);
            }else{
                int anchorIdx=(start-1)>>>ANCHOR_SHIFT;
                LibraryQuery.PageCursor anchor=source.anchorCursor(spec,anchorIdx);
                if(anchor!=null){
                    int skip=start-(anchorIdx<<ANCHOR_SHIFT)-1;
                    keysetPage=spec.pageAfter(db,anchor,count,skip);
                }
            }
            if(keysetPage!=null){
                if(matchesIndex(keysetPage,source,start,count))return keysetPage;
                // Underlying library rows shifted/deleted since readIndex; signal reload.
                return Collections.emptyList();
            }
        }
        return readPageByIds(spec,source,start,end);
    }

    private static boolean matchesIndex(List<Models.MediaItem> page,ScrollIndex source,int start,int expected){
        if(page.size()!=expected)return false;
        for(int i=0;i<expected;i++){
            if(page.get(i).id!=source.idAt(start+i))return false;
        }
        return true;
    }

    private List<Models.MediaItem> readPageByIds(LibraryQuery spec,ScrollIndex source,int start,int end){
        if(spec.feature!=null)spec.feature.check();
        List<Models.MediaItem> ordered=new ArrayList<>(end-start);
        if(start==end)return ordered;
        boolean folded=source.browseRevision!=null;
        boolean insights=LibraryInsights.MODE.equals(spec.mode);
        SmartRule.Sql scope=insights?LibraryInsights.pageScope(db,spec):spec.searchSignal!=null
                ?new SmartRule.Sql("1=1"+com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")+com.animeshelf.app.hidden.HiddenSql.notPending("m"),List.of())
                :folded?spec.whereForIds(db):spec.where(db);
        int batchSize=Math.min(PAGE,Math.max(1,999-scope.args.size()));
        String filter=" WHERE ("+scope.where+") AND m.id IN(";
        // Index order already accounts for custom/manual sorting. Force point reads by
        // rowid for this short list instead of walking the entire visible-media index.
        String normalFrom=folded?"media m NOT INDEXED":spec.similarClusters()?null:spec.from();
        for(int offset=start;offset<end;offset+=batchSize){
            int stop=Math.min(end,offset+batchSize);
            List<String> args=new ArrayList<>(scope.args);
            Set<Long> leaders=spec.similarClusters()?new HashSet<>():null;
            for(int i=offset;i<stop;i++){
                long id=source.idAt(i);
                args.add(Long.toString(id));
                if(leaders!=null){
                    Long leader=source.similarLeaders.get(id);
                    if(leader!=null)leaders.add(leader);
                }
            }
            String from=leaders==null?normalFrom:spec.from(leaders);
            String clause=filter+BulkMetadataEdit.marks(stop-offset)+")";
            String[] bindings=args.toArray(new String[0]);
            List<Models.MediaItem> items=folded?db.windowMedia(from,clause,bindings):
                    db.rawMedia("SELECT "+spec.mediaColumns()+" FROM "+from+clause,bindings);
            if(insights&&!LibraryInsights.readablePage(db,items,spec.searchSignal))return Collections.emptyList();
            Map<Long,Models.MediaItem> found=new HashMap<>();
            for(Models.MediaItem item:items){
                StackSelection.Card card=source.stacks.get(item.id);
                if(card!=null){
                    if(card.stack()!=item.stackId||item.offline)return Collections.emptyList();
                    item.stackVisibleCount=card.count();
                }
                found.put(item.id,item);
            }
            for(int i=offset;i<stop;i++){
                Models.MediaItem item=found.get(source.idAt(i));
                if(item!=null)ordered.add(item);
            }
        }
        return ordered;
    }

    private void requestAdjacent(boolean before){
        int start=before?Math.max(0,windowStart-PAGE):windowEnd;
        int end=before?windowStart:Math.min(total,windowEnd+PAGE);
        if(start==end)return;
        if(inlineExpandAll){
            // Fetch at most half a display window so the existing viewport can stay in the overlap.
            int step=before?-1:1,at=before?end-1:start,edge=before?start-1:end;
            long size=0;
            for(;at!=edge;at+=step){
                StackSelection.Card card=index.stacks.get(index.idAt(at));
                int weight=card==null||inlineCollapsed.contains(card.stack())?1:card.count();
                if(size>0&&size+weight>MAX_INLINE_DISPLAY/2)break;
                size+=weight;
            }
            if(before)start=at+1;
            else end=at;
        }
        LibraryQuery.PageCursor directAfter=null;
        if(!before&&query.supportsKeyset()&&!"name".equals(query.sort)&&!baseWindow.isEmpty()){
            Models.MediaItem tail=baseWindow.get(baseWindow.size()-1);
            if(tail!=null&&windowEnd>0&&tail.id==index.idAt(windowEnd-1)){
                directAfter=query.cursorFor(tail);
            }
        }
        readWindow(start,end,before,false,directAfter);
    }

    private void requestSeek(){
        if(busy||pendingSeek<0)return;
        int start=seekStart(pendingSeek,total);
        readWindow(start,Math.min(total,start+PAGE*2),false,true,null);
    }

    private static int seekStart(int position,int count){
        return Math.max(0,Math.min(position-PAGE/2,count-PAGE*2));
    }

    // A drag may have reversed while this slice was queued. Preserve the single
    // in-flight reader and only start work for the most recent target.
    private boolean obsoleteSeek(int token,int start,int end){
        int destination=pendingSeek;
        if(destination>=start&&destination<end)return false;
        activity.runOnUiThread(()->{
            if(!current(token))return;
            busy=false;
            requestSeek();
        });
        return true;
    }

    private void readWindow(int start,int end,boolean before,boolean seeking,LibraryQuery.PageCursor directAfter){
        int token=generation;
        LibraryQuery spec=query;
        ScrollIndex source=index;
        boolean allInline=inlineExpandAll&&spec.foldStacks;
        Set<Long> collapsed=allInline?Set.copyOf(inlineCollapsed):Set.of();
        int requestedSeek=pendingSeek;
        busy=true;
        worker.execute(()->{
            try{
                WindowSlice slice=allInline&&seeking?inlineRange(source,start,end,requestedSeek,collapsed)
                        :new WindowSlice(start,end);
                int pageStart=slice.start(),pageEnd=slice.end();
                if(seeking&&obsoleteSeek(token,pageStart,pageEnd))return;
                List<Models.MediaItem> page=readPage(spec,source,pageStart,pageEnd,directAfter);
                if(token!=generation)return;
                boolean complete=page.size()==pageEnd-pageStart;
                if(allInline&&seeking&&obsoleteSeek(token,pageStart,pageEnd))return;
                Map<Long,List<Models.MediaItem>> members=allInline&&complete
                        ?loadInlineWindow(page,Set.of(),collapsed,spec):Map.of();
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    if(seeking&&obsoleteSeek(token,pageStart,pageEnd))return;
                    if(!seeking&&(pendingSeek>=0||fastScroll.dragging())){
                        // The old edge's anchor must not compete with a thumb jump.
                        busy=false;
                        requestSeek();
                        return;
                    }
                    if(!seeking&&(grid.hasPendingPosition()||grid.isSmoothScrolling())){
                        busy=false;
                        if(grid.hasPendingPosition())grid.addOnLayoutChangeListener(recheckEdges);
                        return;
                    }
                    if(!seeking&&grid.isMasonry()){
                        // A reversal during I/O can put the opposite edge on screen. Do not
                        // republish the old slice or move the anchor away from the new edge.
                        int first=grid.firstVisibleAdapterPosition(),last=grid.lastVisibleAdapterPosition();
                        int threshold=adjacentThreshold();
                        if(first<0||last<first||(before?first>=threshold
                                :last+1<grid.recyclerAdapter().getItemCount()-threshold)){
                            busy=false;
                            checkVisibleEdges();
                            return;
                        }
                    }
                    if(!complete){
                        Position anchor=pendingSeek>=0?positionAt(pendingSeek,0):position();
                        reload(spec,anchor);
                        return;
                    }
                    if(seeking){
                        int destination=pendingSeek;pendingSeek=-1;
                        boolean smooth=pendingSmoothSeek;
                        int from=pendingSmoothFrom;
                        pendingSmoothSeek=false;pendingSmoothFrom=-1;
                        windowStart=pageStart;windowEnd=pageEnd;
                        if(!smooth){
                            if(grid.getItemAnimator()!=null)grid.getItemAnimator().endAnimations();
                            grid.recyclerAdapter().replaceNextWindow();
                        }
                        if(inlineExpandAll)installAutoWindow(page,members,true);
                        else installWindow(page);
                        if(smooth)smoothMoveTo(destination,from);
                        else{
                            moveTo(destination);
                            grid.endFastScroll();
                        }
                    }else{
                        if(inlineExpandAll)installInlineAdjacent(pageStart,before,page,members);
                        else installAdjacent(pageStart,pageEnd,before,page);
                    }
                    busy=false;
                    requestSeek();
                });
            }catch(Exception error){
                if(!seeking||!obsoleteSeek(token,start,end))failed(token,error);
            }
        });
    }

    private void installInlineAdjacent(int start,boolean before,List<Models.MediaItem> page,
                                       Map<Long,List<Models.MediaItem>> members){
        int lastMedia=grid.lastMediaPosition();
        if(lastMedia>=0){
            // The user can reverse direction while the adjacent page is loading.
            int threshold=adjacentThreshold();
            if(before?grid.firstMediaPosition()>=threshold:lastMedia+1<adapter.getCount()-threshold)return;
        }
        int oldSize=baseWindow.size();
        int base=before?start:windowStart;
        List<Models.MediaItem> combined=new ArrayList<>(oldSize+page.size());
        combined.addAll(before?page:baseWindow);
        combined.addAll(before?baseWindow:page);

        int first=grid.getChildCount()==0?windowStart+(before?0:oldSize-1):firstVisibleIndex();
        int last=lastMedia<0?first:absolutePosition(lastMedia);
        int keepStart=before?page.size()-1:first-base;
        int keepEnd=before?last-base+1:oldSize+1;
        WindowSlice slice=fitInlineWindow(combined,keepStart,keepEnd,!before,item->loadedInlineSize(item,members));
        if(!before&&slice.start()==0){
            List<Models.MediaItem> added=combined.subList(oldSize,slice.end());
            expandedMembers.putAll(members);
            collectInlineCovers(added);
            expandedMembers.keySet().retainAll(expandedCovers.keySet());
            updateInlineOrder();
            baseWindow=List.copyOf(combined.subList(0,slice.end()));
            windowEnd=base+slice.end();
            grid.setInlineStacks(baseWindow,expandedMembers);
            adapter.append(inlineItems(added));
            return;
        }

        long[] anchor=grid.scrollAnchor();
        windowStart=base+slice.start();windowEnd=base+slice.end();
        installAutoWindow(List.copyOf(combined.subList(slice.start(),slice.end())),members,false);
        grid.restoreWindowAnchor(anchor);
    }

    private void installAdjacent(int start,int end,boolean before,List<Models.MediaItem> page){
        List<Models.MediaItem> items=baseWindow;
        int trim=Math.max(0,items.size()+page.size()-WINDOW);
        if(!before&&trim>0&&expandedStacks.isEmpty()&&!grid.isMasonry())trim=grid.firstMediaRowStartAtOrAfter(trim);
        if(!before&&trim==0&&expandedStacks.isEmpty()){
            windowEnd=end;
            List<Models.MediaItem> combined=new ArrayList<>(items);
            combined.addAll(page);
            baseWindow=combined;
            adapter.append(page);
            return;
        }

        long[] anchor=grid.scrollAnchor();
        if(trim>0){
            if(before&&grid.lastMediaPosition()>=0&&absolutePosition(grid.lastMediaPosition())>=windowEnd-trim)return;
            if(!before&&grid.getChildCount()>0&&(firstVisibleIndex()<windowStart+trim
                    ||anchor!=null&&anchor[0]==Long.MIN_VALUE))return;
        }
        List<Models.MediaItem> loaded=new ArrayList<>(items.size()+page.size()-trim);
        if(before){
            loaded.addAll(page);
            loaded.addAll(items.subList(0,items.size()-trim));
            windowStart=start;
            windowEnd-=trim;
        }else{
            loaded.addAll(items.subList(trim,items.size()));
            loaded.addAll(page);
            windowStart+=trim;
            windowEnd=end;
        }
        installWindow(loaded);
        // Natural paging changes local indices, not the user's scroll intent. Keep the
        // current pixel offset without cancelling RecyclerView's active fling.
        grid.restoreWindowAnchor(anchor);
    }

    @Override public int totalItems(){return total;}
    @Override public int loadedItems(){return adapter.getCount();}
    @Override public void cancelPendingSeek(){
        if(smoothStart!=null){
            grid.removeCallbacks(smoothStart);
            smoothStart=null;
        }
        if(pendingSeek<0)return;
        pendingSeek=-1;
        pendingSmoothSeek=false;
        pendingSmoothFrom=-1;
        grid.endFastScroll();
    }

    @Override public int seek(int position){
        if(!initialized||closed||total==0)return firstVisibleIndex();
        seekGeneration++;
        masonryViewer=null;
        int target=Math.max(0,Math.min(total-1,position));
        pendingSmoothSeek=false;
        pendingSmoothFrom=-1;
        int reserve=grid.isMasonry()?Math.max(32,Math.min(PAGE/2,grid.estimatedScreenItems())):32;
        int lastSeekable=windowEnd==total?windowEnd:Math.max(windowStart+1,windowEnd-reserve);
        if(target>=windowStart&&target<lastSeekable&&!adapter.getItems().isEmpty()){
            pendingSeek=-1;
            return moveTo(target);
        }
        pendingSeek=target;
        requestSeek();
        return target;
    }

    public boolean locateMediaSmoothly(long mediaId){
        if(!initialized||closed||total==0)return false;
        int target=index.position(mediaId);
        if(target<0)return false;
        seekGeneration++;
        if(target>=windowStart&&target<windowEnd&&!adapter.getItems().isEmpty()){
            pendingSeek=-1;
            pendingSmoothSeek=false;
            pendingSmoothFrom=-1;
            return grid.smoothScrollToMediaIdTop(mediaId);
        }
        pendingSmoothFrom=firstVisibleIndex();
        pendingSmoothSeek=true;
        pendingSeek=target;
        requestSeek();
        return true;
    }

    private void smoothMoveTo(int target,int from){
        if(adapter.getCount()==0)return;
        int localTarget=localPosition(target);
        int runway=Math.min(PAGE/3,Math.max(grid.estimatedColumns()*5,12));
        int localRunway=from>=0&&from<target
                ?Math.max(0,localTarget-runway)
                :Math.min(adapter.getCount()-1,localTarget+runway);
        grid.scrollToMedia(localRunway,localRunway==0&&windowStart==0,false);
        int token=generation;
        if(smoothStart!=null)grid.removeCallbacks(smoothStart);
        smoothStart=()->{
            smoothStart=null;
            if(current(token)&&pendingSeek<0)grid.smoothScrollToMediaTop(localTarget);
        };
        grid.post(smoothStart);
    }

    private int moveTo(int target){
        if(adapter.getCount()==0)return target;
        int first=grid.scrollToMedia(localPosition(target),target==0,target==total-1);
        return absolutePosition(first);
    }

    private int localPosition(int position){
        int low=0,high=Math.max(0,adapter.getCount()-1);
        while(low<high){
            int middle=(low+high)/2;
            if(absolutePosition(middle)<position)low=middle+1;
            else high=middle;
        }
        return low;
    }

    int absolutePosition(int local){
        if(local<0||local>=adapter.getCount())return Math.max(0,windowStart);
        return Math.max(0,index.position(representativeId(adapter.getItem(local).id)));
    }

    @Override public int firstVisibleIndex(){return absolutePosition(grid.firstMediaPosition());}

    @Override public boolean waitingForSeek(){return pendingSeek>=0;}

    @Override public float scrollFraction(){
        if(total<=1||windowStart==0&&!grid.canScrollVertically(-1))return 0;
        if(windowEnd==total&&!grid.canScrollVertically(1))return 1;
        return (float)firstVisibleIndex()/(total-1);
    }

    private static java.text.SimpleDateFormat dateFormat(LibraryQuery spec){
        String pattern="year".equals(spec.grouping)?"yyyy":"month".equals(spec.grouping)?"yyyy/MM":"yyyy/MM/dd";
        return new java.text.SimpleDateFormat(pattern,Locale.ROOT);
    }

    int anchorCountForTest(){return index.anchorCount();}

    @Override public String label(int position){
        if(position<0||position>=index.size())return "";
        // Prefer exact in-window item label when position is currently loaded in RAM.
        if(position>=windowStart&&position<windowEnd){
            int local=position-windowStart;
            if(local>=0&&local<baseWindow.size()){
                Models.MediaItem item=baseWindow.get(local);
                if(item!=null&&item.id==index.idAt(position)){
                    return formatItemLabel(item,position);
                }
            }
        }
        // Dates change at local calendar boundaries, not at page or sampling boundaries.
        if(index.dateRuns!=null)return formatDateLabel(index.dateRuns.at(position));
        // Other sorts use the 256-stride sampled anchors (or exact tail anchor).
        if(index.isLast(position)){
            String cached=index.formattedLastCache;
            if(cached==null){
                cached=formatRawLabel(index.lastNumeric,index.lastText,position);
                index.formattedLastCache=cached;
            }
            return cached;
        }
        if(index.anchorCount<=0)return "";
        int slot=index.sampleSlot(position);
        String cached=index.formattedAnchorCache[slot];
        if(cached==null){
            long num=index.anchorNumeric!=null?index.anchorNumeric[slot]:0L;
            String txt=index.anchorText!=null?index.anchorText[slot]:null;
            cached=formatRawLabel(num,txt,slot<<ANCHOR_SHIFT);
            index.formattedAnchorCache[slot]=cached;
        }
        return cached;
    }

    private String formatItemLabel(Models.MediaItem item,int position){
        if(MediaSections.chronological(query.sort)){
            long date=MediaSections.timestamp(item,query.sort);
            return formatDateLabel(date);
        }
        switch(query.sort){
            case "rating":
                return item.rating==0?"0 · 未评分":item.rating+" 星";
            case "size":
                return Ui.size(item.size);
            case "path":{
                String value=item.path;
                if((value==null||value.isEmpty())&&item.volume!=null&&item.name!=null){
                    value=StoragePaths.media(item.volume,item.relativePath,item.name);
                }
                return value==null||value.isEmpty()?"文件路径未知":value;
            }
            default:
                return item.name==null||item.name.isEmpty()?"第 "+(position+1)+" 张":item.name;
        }
    }

    private String formatRawLabel(long numericValue,String textValue,int fallbackPosition){
        if(MediaSections.chronological(query.sort)){
            return formatDateLabel(numericValue);
        }
        switch(query.sort){
            case "rating":{
                int rating=(int)numericValue;
                return rating==0?"0 · 未评分":rating+" 星";
            }
            case "size":
                return Ui.size(numericValue);
            case "path":
                return textValue==null||textValue.isEmpty()?"文件路径未知":textValue;
            default:
                return textValue==null||textValue.isEmpty()?"第 "+(fallbackPosition+1)+" 张":textValue;
        }
    }

    private String formatDateLabel(long millis){
        if(LibrarySchema.validTime(millis)==0)return query.similarClusters()?"日期未知":"时间未知";
        if(dateLabel==null)dateLabel=dateFormat(query);
        scratchDate.setTime(millis);
        return dateLabel.format(scratchDate);
    }
    @Override public boolean showsFullPath(){return "path".equals(query.sort);}

    private boolean current(int token){return !closed&&token==generation&&!activity.isFinishing();}
    private void failed(int token,Exception error){
        activity.runOnUiThread(()->{
            if(!current(token))return;
            busy=false;pendingSeek=-1;firstSearchRevision=null;
            grid.endFastScroll();
            pendingQuery=null;pendingPosition=null;
            queryFailed=true;
            initialized=selectionToken!=null;
            if(loadError==null)Ui.toast(activity,SidecarManager.message(error));else loadError.accept(error);
        });
    }

    public void toggleAll(){
        if(inlineExpandAll){selectInlineScope(null,true,null);return;}
        IdOrder order=displayOrder();
        if(order.size()>0&&adapter.getSelected().size()>=order.size()){
            boolean allSelected=true;
            for(int i=0;i<order.size();i++){
                if(!adapter.getSelected().contains(order.idAt(i))){allSelected=false;break;}
            }
            if(allSelected){
                adapter.setSelectionMode(false);changed.accept(total);
                return;
            }
        }
        selectAll();
    }
    public void selectAll(){
        if(!initialized||closed||index.isEmpty())return;
        if(inlineExpandAll){selectInlineScope(null,false,null);return;}
        Set<Long> sel=adapter.getSelected();
        sel.clear();
        IdOrder order=displayOrder();
        for(int i=0;i<order.size();i++)sel.add(order.idAt(i));
        adapter.setSelectionMode(true);
        changed.accept(total);
    }
    public void selectGroup(String groupKey,Runnable onComplete){
        selectGroup(groupKey,onComplete,()->true);
    }
    public void selectGroup(String groupKey,Runnable onComplete,java.util.function.BooleanSupplier stillAllowed){
        if(!initialized||closed||groupKey==null||index.isEmpty()||"none".equals(query.grouping))return;
        if(inlineExpandAll){selectInlineScope(groupKey,true,onComplete);return;}
        final int token=generation;
        final LibraryQuery spec=LibraryQuery.parse(query.json());
        worker.execute(()->{
            try{
                List<Long> groupIds=MediaSections.groupIds(db,spec,groupKey);
                activity.runOnUiThread(()->{
                    if(!current(token)||groupIds.isEmpty()||!stillAllowed.getAsBoolean())return;
                    List<Long> cards=groupIds;
                    if(!expandedStacks.isEmpty()){
                        Set<Long> representatives=new HashSet<>(groupIds);
                        cards=new ArrayList<>(groupIds);
                        for(long stack:expandedStacks){
                            Long cover=expandedCovers.get(stack);
                            if(representatives.contains(cover))
                                for(Models.MediaItem member:expandedMembers.get(stack))
                                    if(member.id!=cover)cards.add(member.id);
                        }
                    }
                    Set<Long> selected=adapter.getSelected();
                    if(adapter.isSelectionMode()&&selected.containsAll(cards)){
                        selected.removeAll(cards);
                        if(selected.isEmpty())adapter.setSelectionMode(false);
                        else adapter.notifyDataSetChanged();
                    }else{
                        selected.addAll(cards);
                        adapter.setSelectionMode(true);
                    }
                    changed.accept(total);
                    if(onComplete!=null)onComplete.run();
                });
            }catch(Exception ignored){}
        });
    }
    private void selectInlineScope(String groupKey,boolean toggle,Runnable onComplete){
        if(!initialized||closed||index.isEmpty())return;
        int token=generation;
        boolean wasSelecting=adapter.isSelectionMode();
        ScrollIndex source=index;
        LibraryQuery scope=query;
        Set<Long> collapsed=Set.copyOf(inlineCollapsed);
        worker.execute(()->{
            try{
                List<Long> cards=groupKey==null?source.idList():MediaSections.groupIds(db,scope,groupKey);
                Map<Long,Long> covers=new HashMap<>();
                for(long id:cards){
                    StackSelection.Card card=source.stacks.get(id);
                    if(card!=null&&!collapsed.contains(card.stack()))covers.put(card.stack(),id);
                }
                Set<Long> selectedIds=new LinkedHashSet<>(cards);
                if(!covers.isEmpty())selectedIds.addAll(new StackRepository(db).expand(List.of(),covers.keySet(),scope));
                activity.runOnUiThread(()->{
                    if(!current(token)||!inlineExpandAll||!inlineCollapsed.equals(collapsed)||selectedIds.isEmpty()
                            ||wasSelecting&&!adapter.isSelectionMode())return;
                    Set<Long> current=adapter.getSelected();
                    boolean clear=toggle&&adapter.isSelectionMode()&&current.containsAll(selectedIds);
                    if(groupKey==null)current.clear();
                    if(clear)current.removeAll(selectedIds);
                    else{
                        current.addAll(selectedIds);
                        selectedInlineCovers.putAll(covers);
                    }
                    updateInlineOrder();
                    adapter.setSelectionMode(!current.isEmpty());
                    changed.accept(total);
                    if(onComplete!=null)onComplete.run();
                });
            }catch(Exception error){
                activity.runOnUiThread(()->{if(current(token))Ui.toast(activity,SidecarManager.message(error));});
            }
        });
    }

    @Override public void close(){
        stackViewChanged=null;
        closed=true;generation++;
        if(searchSignal!=null)searchSignal.cancel();
        clearInline();
        grid.setInlineStacks(null,Map.of());
        fastScroll.reset();
        grid.removeOnScrollListener(scrollListener);
        grid.removeOnLayoutChangeListener(recheckEdges);
        if(grid.touchOverlay()==fastScroll)grid.setTouchOverlay(null);
        if(grid.pagedHost()==this){grid.setPagedHost(null);grid.setSectionFallbackProvider(null);adapter.selectionOrder=null;}
        worker.shutdownNow();
    }
}
