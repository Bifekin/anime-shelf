package com.animeshelf.app;

import android.app.Activity;
import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.grid.MediaRecyclerView;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

public final class PagedGrid implements AutoCloseable {
    private static final int PAGE=240;
    private static final int WINDOW=PAGE*4;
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
    private int windowStart,windowEnd,pendingSeek=-1;
    private boolean busy,closed,initialized;
    private ScrollIndex index=ScrollIndex.EMPTY;
    private LibraryQuery pendingQuery;
    private Position pendingPosition;
    private java.text.SimpleDateFormat dateLabel;
    private java.util.function.Consumer<Exception> loadError;
    private int lastScrollFirst=-1,lastPrefetchStart=-1,lastPrefetchEnd=-1;
    Runnable scrollSettled=()->{};

    record Position(long[] ids,int index,int prefix,int offset) {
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

    static final class ScrollIndex {
        static final ScrollIndex EMPTY=new ScrollIndex(new long[0],0,new LongIntMap(16),null,null,0L);
        final long[] ids;
        final int size;
        private final LongIntMap positions;
        final long[] numericLabels;
        final String[] textLabels;
        final long idsHash;

        ScrollIndex(long[] ids,int size,LongIntMap positions,long[] numericLabels,String[] textLabels,long idsHash){
            this.ids=ids;
            this.size=size;
            this.positions=positions;
            this.numericLabels=numericLabels;
            this.textLabels=textLabels;
            this.idsHash=idsHash;
        }

        int size(){return size;}
        boolean isEmpty(){return size==0;}
        long idAt(int index){return ids[index];}
        int position(long id){return positions.get(id);}

        List<Long> idList(){
            return new AbstractList<Long>(){
                @Override public Long get(int i){return ids[i];}
                @Override public int size(){return size;}
            };
        }
    }

    static final class IndexedRange {
        final ScrollIndex order;
        private final int start;
        private final Set<Long> before;
        private final boolean select;
        private int end=-1;

        IndexedRange(ScrollIndex order,int start,Set<Long> selected,boolean select){
            this.order=order;
            this.start=start;
            before=new HashSet<>(selected);
            this.select=select;
        }

        boolean move(Set<Long> selected,long id){
            int next=order.position(id);
            if(next<0||next==end)return false;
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
                if(select)selected.add(id);
                else selected.remove(id);
            }
        }

        private void restore(Set<Long> selected,int from,int to){
            for(int at=from;at<=to;at++){
                long id=order.idAt(at);
                if(before.contains(id))selected.add(id);
                else selected.remove(id);
            }
        }
    }

    IndexedRange startRange(long id,long prior,Set<Long> selected,boolean select){
        int tapped=index.position(id);
        if(tapped<0)return null;
        int anchor=index.position(prior);
        return new IndexedRange(index,anchor<0?tapped:anchor,selected,select);
    }

    boolean currentRange(IndexedRange range){return range.order==index;}

    private List<Long> orderedSelection(Set<Long> selection){
        List<Long> result=new ArrayList<>(selection.size());
        if(selection.size()<index.size()/8){
            result.addAll(selection);
            result.sort(Comparator.comparingInt(id->{
                int pos=index.position(id);
                return pos>=0?pos:Integer.MAX_VALUE;
            }));
        }else{
            for(int i=0;i<index.size;i++){
                long id=index.ids[i];
                if(selection.contains(id))result.add(id);
            }
            for(long id:selection)if(index.position(id)<0)result.add(id);
        }
        return result;
    }

    public PagedGrid(Activity activity,MediaRecyclerView grid,MediaAdapter items,IntConsumer changed){
        this.activity=activity;this.grid=grid;db=AppDatabase.get(activity);adapter=items;this.changed=changed;
        fastScroll=new MediaFastScroll(grid,this);
        fastScroll.setSectionLabelProvider(grid::currentSectionLabel);
        grid.setTouchOverlay(fastScroll);
        grid.setPagedHost(this);
        grid.setSectionFallbackProvider(()->label(firstVisibleIndex()));
        adapter.selectionOrder=this::orderedSelection;
        grid.setVerticalScrollBarEnabled(false);
        scrollListener=new RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(@NonNull RecyclerView view,int state){
                if(state==RecyclerView.SCROLL_STATE_IDLE)scrollSettled.run();
            }
            @Override public void onScrolled(@NonNull RecyclerView view,int dx,int dy){
                int first=grid.firstVisibleAdapterPosition();
                int last=grid.lastVisibleAdapterPosition();
                int visible=first>=0&&last>=first?(last-first+1):0;
                onMediaScroll(first,visible,grid.recyclerAdapter().getItemCount());
            }
        };
        grid.addOnScrollListener(scrollListener);
    }

    void onMediaScroll(int first,int visible,int count){
        fastScroll.scrolled();
        int direction=lastScrollFirst<0?1:Integer.compare(first,lastScrollFirst);
        lastScrollFirst=first;
        if(visible==0||closed||!initialized||fastScroll.dragging())return;
        if(direction!=0&&pendingSeek<0&&adapter.getCount()>0){
            int cols=Math.max(1,grid.mediaColumns());
            int lookahead=cols*2;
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
                ThumbnailLoader.get(activity).prefetchRange(adapter.getItems(),start,end,MediaAdapter.thumbBucket(grid.mediaSide()));
            }
        }
        if(busy||pendingSeek>=0)return;
        int threshold=Math.max(36,grid.mediaColumns()*16);
        if(first<threshold&&windowStart>0)requestAdjacent(true);
        else if(first+visible>=count-threshold&&windowEnd<total)requestAdjacent(false);
    }

    public void load(LibraryQuery source){load(source,null);}

    void load(LibraryQuery source,Position position){
        if(closed)return;
        initialized=false;total=0;selectionToken=null;selectionCount=-1;selectionHash=0L;
        index=ScrollIndex.EMPTY;windowStart=windowEnd=0;
        query=LibraryQuery.parse(source.json());
        grid.setFirstWindow(true);
        grid.configure(query);
        adapter.setSelectionMode(false);
        adapter.setItems(Collections.emptyList());
        changed.accept(0);
        reload(query,position);
    }

    public void filter(LibraryQuery source){
        if(closed)return;
        if(!initialized&&adapter.getCount()==0){load(source);return;}
        adapter.setSelectionMode(false);
        changed.accept(total);
        Position anchor=pendingQuery!=null&&pendingQuery.json().equals(source.json())?pendingPosition
                :query.json().equals(source.json())?position():null;
        reload(source,anchor);
    }

    public void refreshVisible(MediaRecyclerView grid){refreshAt(position());}

    void refreshAt(Position anchor){
        if(closed)return;
        if(pendingQuery!=null)reload(pendingQuery,pendingPosition);
        else if(initialized)reload(query,anchor);
    }

    public boolean ready(){return initialized;}
    public void onLoadError(java.util.function.Consumer<Exception> callback){loadError=callback;}

    Position position(){
        if(!initialized||grid.getChildCount()==0)return null;
        if(windowStart==0&&!grid.canScrollVertically(-1))return new Position(new long[0],0,0,0);
        long[] anchor=grid.scrollAnchor();
        if(anchor==null)return null;
        if(anchor[0]==Long.MIN_VALUE)return new Position(new long[0],0,(int)anchor[1],(int)anchor[2]);
        int at=index.position(anchor[0]);
        return at<0?null:positionAt(at,(int)anchor[1]);
    }

    private Position positionAt(int at,int offset){
        long[] ids=new long[Math.min(17,index.size())];
        int used=0;
        ids[used++]=index.idAt(at);
        for(int distance=1;used<ids.length;distance++){
            if(at+distance<index.size())ids[used++]=index.idAt(at+distance);
            if(used<ids.length&&at-distance>=0)ids[used++]=index.idAt(at-distance);
        }
        return new Position(ids,at,-1,offset);
    }

    private void reload(LibraryQuery source,Position position){
        int token=++generation;
        worker.getQueue().clear();
        pendingSeek=-1;
        lastScrollFirst=-1;lastPrefetchStart=-1;lastPrefetchEnd=-1;
        fastScroll.reset();
        busy=true;initialized=false;
        LibraryQuery spec=LibraryQuery.parse(source.json());
        pendingQuery=spec;
        pendingPosition=position;
        int previousStart=windowStart;
        String prevToken=selectionToken;
        long prevHash=selectionHash;
        int prevCount=selectionCount;
        worker.execute(()->{
            try{
                for(int attempt=0;attempt<2;attempt++){
                    ScrollIndex loaded=readIndex(spec,token);
                    if(loaded==null||token!=generation)return;
                    int count=loaded.size();
                    int location=position==null?0:position.locate(loaded,count);
                    int start=location<PAGE&&(position==null||previousStart==0||position.prefix()>=0)?0:seekStart(location,count);
                    int end=Math.min(count,start+(position==null?PAGE:PAGE*2));
                    List<Models.MediaItem> page=readPage(spec,loaded,start,end);
                    if(token!=generation)return;
                    if(page.size()!=end-start)continue;
                    Map<String,Integer> sections=MediaSections.counts(db,spec);
                    if(token!=generation)return;
                    String saved=(prevToken!=null&&count==prevCount&&loaded.idsHash==prevHash)
                            ?prevToken:SelectionStore.save(activity,loaded.idList());
                    final int limit=end;
                    final int fallback=location;
                    activity.runOnUiThread(()->{
                        if(!current(token))return;
                        pendingQuery=null;pendingPosition=null;
                        query=spec;index=loaded;selectionToken=saved;selectionHash=loaded.idsHash;selectionCount=count;total=count;
                        windowStart=start;windowEnd=limit;
                        dateLabel=dateFormat(spec);
                        grid.setFirstWindow(start==0);
                        grid.configure(spec);grid.setSectionCounts(sections);
                        adapter.getSelected().removeIf(id->loaded.position(id)<0);
                        if(adapter.getSelected().isEmpty())adapter.setSelectionMode(false);
                        adapter.replaceWindow(page);
                        if(position!=null&&position.prefix()>=0&&grid.hasPrefix())
                            grid.restoreAnchor(new long[]{Long.MIN_VALUE,position.prefix(),position.offset()});
                        else if(position!=null&&position.ids().length>0&&!page.isEmpty())
                            grid.restoreAnchor(new long[]{loaded.idAt(fallback),position.offset()});
                        else if(grid.hasPrefix()||!page.isEmpty())grid.setSelectionFromTop(0,0);
                        busy=false;initialized=true;
                        changed.accept(total);
                    });
                    return;
                }
                throw new IllegalStateException("图库正在更新，请稍后刷新");
            }catch(Exception error){failed(token,error);}
        });
    }

    private ScrollIndex readIndex(LibraryQuery spec,int token){
        boolean numeric;
        String value;
        if(MediaSections.chronological(spec.sort)){
            value=MediaSections.expression(spec.sort);
            numeric=true;
        }else switch(spec.sort){
            case "rating":value="m.rating";numeric=true;break;
            case "size":value="m.size";numeric=true;break;
            case "path":value="m.path,m.volume,m.relative_path,m.name";numeric=false;break;
            default:value="m.name";numeric=false;break;
        }
        SmartRule.Sql where=spec.where(db);
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.id,"+value+" FROM "+spec.from()
                +" WHERE "+where.where+" ORDER BY "+spec.order(),where.args.toArray(new String[0]))){
            int expected=Math.max(16,rows.getCount());
            long[] ids=new long[expected];
            long[] numLabels=numeric?new long[expected]:null;
            String[] txtLabels=numeric?null:new String[expected];
            LongIntMap positions=new LongIntMap(expected);
            int n=0;
            long hash=0xcbf29ce484222325L;
            while(rows.moveToNext()){
                if((n&127)==0&&token!=generation)return null;
                if(n==ids.length){
                    int grow=ids.length+(ids.length>>1)+16;
                    ids=Arrays.copyOf(ids,grow);
                    if(numeric)numLabels=Arrays.copyOf(numLabels,grow);
                    else txtLabels=Arrays.copyOf(txtLabels,grow);
                }
                long id=rows.getLong(0);
                ids[n]=id;
                positions.put(id,n);
                hash=(hash^id)*0x100000001b3L;
                if(numeric){
                    numLabels[n]=rows.isNull(1)?0L:rows.getLong(1);
                }else{
                    String label=rows.getString(1);
                    if("path".equals(spec.sort)&&(label==null||label.isEmpty())&&!rows.isNull(2)&&!rows.isNull(4))
                        label=StoragePaths.media(rows.getString(2),rows.getString(3),rows.getString(4));
                    txtLabels[n]=label;
                }
                n++;
            }
            if(n==0)return ScrollIndex.EMPTY;
            return new ScrollIndex(ids,n,positions,numLabels,txtLabels,hash);
        }
    }

    private List<Models.MediaItem> readPage(LibraryQuery spec,ScrollIndex source,int start,int end){
        List<Models.MediaItem> ordered=new ArrayList<>(end-start);
        if(start==end)return ordered;
        SmartRule.Sql scope=spec.where(db);
        int batchSize=Math.min(PAGE,Math.max(1,999-scope.args.size()));
        String select="SELECT "+spec.mediaColumns()+" FROM "+spec.from()+" WHERE ("+scope.where+") AND m.id IN(";
        for(int offset=start;offset<end;offset+=batchSize){
            int stop=Math.min(end,offset+batchSize);
            List<String> args=new ArrayList<>(scope.args);
            for(int i=offset;i<stop;i++)args.add(Long.toString(source.idAt(i)));
            String marks=String.join(",",Collections.nCopies(stop-offset,"?"));
            Map<Long,Models.MediaItem> found=new HashMap<>();
            for(Models.MediaItem item:db.rawMedia(select+marks+")",args.toArray(new String[0])))
                found.put(item.id,item);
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
        readWindow(start,end,before,false);
    }

    private void requestSeek(){
        if(busy||pendingSeek<0)return;
        int start=seekStart(pendingSeek,total);
        readWindow(start,Math.min(total,start+PAGE*2),false,true);
    }

    private static int seekStart(int position,int count){
        return Math.max(0,Math.min(position-PAGE/2,count-PAGE*2));
    }

    private void readWindow(int start,int end,boolean before,boolean seeking){
        int token=generation;
        LibraryQuery spec=query;
        ScrollIndex source=index;
        busy=true;
        worker.execute(()->{
            try{
                List<Models.MediaItem> page=readPage(spec,source,start,end);
                activity.runOnUiThread(()->{
                    if(!current(token))return;
                    if(page.size()!=end-start){
                        Position anchor=pendingSeek>=0?positionAt(pendingSeek,0):position();
                        reload(spec,anchor);
                        return;
                    }
                    if(seeking){
                        if(pendingSeek>=start&&pendingSeek<end){
                            int destination=pendingSeek;pendingSeek=-1;
                            windowStart=start;windowEnd=end;
                            grid.setFirstWindow(start==0);
                            adapter.replaceWindow(page);
                            moveTo(destination);
                        }
                    }else if(pendingSeek<0)installAdjacent(start,end,before,page);
                    busy=false;
                    requestSeek();
                });
            }catch(Exception error){failed(token,error);}
        });
    }

    private void installAdjacent(int start,int end,boolean before,List<Models.MediaItem> page){
        List<Models.MediaItem> items=adapter.getItems();
        int trim=Math.max(0,items.size()+page.size()-WINDOW);
        if(!before&&trim>0)trim=grid.firstMediaRowStartAtOrAfter(trim);
        if(!before&&trim==0){
            windowEnd=end;
            adapter.append(page);
            return;
        }

        long[] anchor=grid.scrollAnchor();
        if(trim>0){
            if(before&&grid.lastMediaPosition()>=items.size()-trim)return;
            if(!before&&grid.getChildCount()>0&&(grid.firstMediaPosition()<trim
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
        grid.setFirstWindow(windowStart==0);
        adapter.replaceWindow(loaded);
        grid.restoreAnchor(anchor);
    }

    int seek(int position){
        if(!initialized||closed||total==0)return firstVisibleIndex();
        int target=Math.max(0,Math.min(total-1,position));
        int lastSeekable=windowEnd==total?windowEnd:Math.max(windowStart+1,windowEnd-32);
        if(target>=windowStart&&target<lastSeekable&&!adapter.getItems().isEmpty()){
            pendingSeek=-1;
            return moveTo(target);
        }
        pendingSeek=target;
        requestSeek();
        return target;
    }

    private int moveTo(int target){
        if(adapter.getCount()==0)return target;
        int first=grid.scrollToMedia(localPosition(target),target==0,target==total-1);
        return absolutePosition(first);
    }

    private int localPosition(int position){
        int low=0,high=Math.max(0,adapter.getCount()-1);
        while(low<high){
            int middle=(low+high+1)/2;
            if(absolutePosition(middle)<=position)low=middle;
            else high=middle-1;
        }
        return low;
    }

    int absolutePosition(int local){
        if(local<0||local>=adapter.getCount())return Math.max(0,windowStart);
        return Math.max(0,index.position(adapter.getItem(local).id));
    }

    int firstVisibleIndex(){return absolutePosition(grid.firstMediaPosition());}

    boolean waitingForSeek(){return pendingSeek>=0;}

    float scrollFraction(){
        if(total<=1||windowStart==0&&!grid.canScrollVertically(-1))return 0;
        if(windowEnd==total&&!grid.canScrollVertically(1))return 1;
        return (float)firstVisibleIndex()/(total-1);
    }

    private static java.text.SimpleDateFormat dateFormat(LibraryQuery spec){
        String pattern="year".equals(spec.grouping)?"yyyy":"month".equals(spec.grouping)?"yyyy/MM":"yyyy/MM/dd";
        return new java.text.SimpleDateFormat(pattern,Locale.ROOT);
    }

    String label(int position){
        if(position<0||position>=index.size())return "";
        if(MediaSections.chronological(query.sort)){
            long date=index.numericLabels!=null?index.numericLabels[position]:0L;
            return date>0?dateLabel.format(new Date(date)):"日期未知";
        }
        switch(query.sort){
            case "rating":
                int rating=index.numericLabels!=null?(int)index.numericLabels[position]:0;
                return rating==0?"0 · 未评分":rating+" 星";
            case "size":
                return Ui.size(index.numericLabels!=null?index.numericLabels[position]:0L);
            case "path":{
                String value=index.textLabels!=null?index.textLabels[position]:null;
                return value==null||value.isEmpty()?"文件路径未知":value;
            }
            default:{
                String value=index.textLabels!=null?index.textLabels[position]:null;
                return value==null||value.isEmpty()?"第 "+(position+1)+" 张":value;
            }
        }
    }
    boolean showsFullPath(){return "path".equals(query.sort);}

    private boolean current(int token){return !closed&&token==generation&&!activity.isFinishing();}
    private void failed(int token,Exception error){
        activity.runOnUiThread(()->{
            if(!current(token))return;
            busy=false;pendingSeek=-1;
            pendingQuery=null;pendingPosition=null;
            initialized=selectionToken!=null;
            if(loadError==null)Ui.toast(activity,SidecarManager.message(error));else loadError.accept(error);
        });
    }

    public void toggleAll(){
        if(!index.isEmpty()&&adapter.getSelected().size()>=index.size()){
            boolean allSelected=true;
            for(int i=0;i<index.size;i++){
                if(!adapter.getSelected().contains(index.ids[i])){allSelected=false;break;}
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
        Set<Long> sel=adapter.getSelected();
        sel.clear();
        for(int i=0;i<index.size;i++)sel.add(index.ids[i]);
        adapter.setSelectionMode(true);
        changed.accept(total);
    }
    @Override public void close(){
        closed=true;generation++;
        fastScroll.reset();
        grid.removeOnScrollListener(scrollListener);
        if(grid.touchOverlay()==fastScroll)grid.setTouchOverlay(null);
        if(grid.pagedHost()==this){grid.setPagedHost(null);grid.setSectionFallbackProvider(null);adapter.selectionOrder=null;}
        worker.shutdownNow();
    }
}
