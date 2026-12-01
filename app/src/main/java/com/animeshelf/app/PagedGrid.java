package com.animeshelf.app;

import android.app.Activity;
import android.database.Cursor;
import android.widget.AbsListView;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

public final class PagedGrid implements AutoCloseable {
    private static final int PAGE=240;
    private static final int WINDOW=PAGE*4;
    final Activity activity;
    final AppDatabase db;
    final MediaAdapter adapter;
    final MediaGridView grid;
    final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new LinkedBlockingQueue<>());
    final IntConsumer changed;
    final MediaFastScroll fastScroll;
    public LibraryQuery query=new LibraryQuery();
    public int total;
    public String selectionToken;
    private volatile int generation;
    private int windowStart,windowEnd,pendingSeek=-1;
    private boolean busy,closed,initialized;
    private ScrollIndex index=new ScrollIndex();
    private LibraryQuery pendingQuery;
    private Position pendingPosition;
    private java.text.SimpleDateFormat dateLabel;
    private java.util.function.Consumer<Exception> loadError;
    Runnable scrollSettled=()->{};

    record Position(long[] ids,int index,int prefix,int offset) {
        int locate(Map<Long,Integer> positions,int count){
            for(long id:ids){
                Integer found=positions.get(id);
                if(found!=null)return found;
            }
            return Math.max(0,Math.min(index,count-1));
        }
    }

    static final class ScrollIndex {
        final List<Long> ids=new ArrayList<>();
        final Map<Long,Integer> positions=new HashMap<>();
        final List<String> labels=new ArrayList<>();
        int position(long id){return positions.getOrDefault(id,-1);}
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
                long id=order.ids.get(at);
                if(select)selected.add(id);
                else selected.remove(id);
            }
        }

        private void restore(Set<Long> selected,int from,int to){
            for(int at=from;at<=to;at++){
                long id=order.ids.get(at);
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
        if(selection.size()<index.ids.size()/8){
            result.addAll(selection);
            result.sort(Comparator.comparingInt(id->index.positions.getOrDefault(id,Integer.MAX_VALUE)));
        }else{
            for(long id:index.ids)if(selection.contains(id))result.add(id);
            for(long id:selection)if(index.position(id)<0)result.add(id);
        }
        return result;
    }

    public PagedGrid(Activity activity,MediaGridView grid,MediaAdapter items,IntConsumer changed){
        this.activity=activity;this.grid=grid;db=AppDatabase.get(activity);adapter=items;this.changed=changed;
        fastScroll=new MediaFastScroll(grid,this);
        grid.fastScroll=fastScroll;
        grid.pagedGrid=this;
        adapter.selectionOrder=this::orderedSelection;
        grid.setFastScrollEnabled(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView view,int state){
                if(state==SCROLL_STATE_IDLE)scrollSettled.run();
            }
            @Override public void onScroll(AbsListView view,int first,int visible,int count){
                onMediaScroll(first,visible,count);
            }
        });
    }

    void onMediaScroll(int first,int visible,int count){
        fastScroll.scrolled();
        if(visible==0||busy||closed||!initialized||fastScroll.dragging()||pendingSeek>=0)return;
        if(first<36&&windowStart>0)requestAdjacent(true);
        else if(first+visible>=count-36&&windowEnd<total)requestAdjacent(false);
    }

    public void load(LibraryQuery source){load(source,null);}

    void load(LibraryQuery source,Position position){
        if(closed)return;
        initialized=false;total=0;selectionToken=null;
        index=new ScrollIndex();windowStart=windowEnd=0;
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

    public void refreshVisible(MediaGridView grid){refreshAt(position());}

    void refreshAt(Position anchor){
        if(closed)return;
        if(pendingQuery!=null)reload(pendingQuery,pendingPosition);
        else if(initialized)reload(query,anchor);
    }

    boolean ready(){return initialized;}
    void onLoadError(java.util.function.Consumer<Exception> callback){loadError=callback;}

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
        long[] ids=new long[Math.min(17,index.ids.size())];
        int used=0;
        ids[used++]=index.ids.get(at);
        for(int distance=1;used<ids.length;distance++){
            if(at+distance<index.ids.size())ids[used++]=index.ids.get(at+distance);
            if(used<ids.length&&at-distance>=0)ids[used++]=index.ids.get(at-distance);
        }
        return new Position(ids,at,-1,offset);
    }

    private void reload(LibraryQuery source,Position position){
        int token=++generation;
        worker.getQueue().clear();
        pendingSeek=-1;
        fastScroll.reset();
        busy=true;initialized=false;
        LibraryQuery spec=LibraryQuery.parse(source.json());
        pendingQuery=spec;
        pendingPosition=position;
        int previousStart=windowStart;
        worker.execute(()->{
            try{
                for(int attempt=0;attempt<2;attempt++){
                    ScrollIndex loaded=readIndex(spec,token);
                    if(loaded==null||token!=generation)return;
                    int count=loaded.ids.size();
                    int location=position==null?0:position.locate(loaded.positions,count);
                    int start=location<PAGE&&(position==null||previousStart==0||position.prefix()>=0)?0:seekStart(location,count);
                    int end=Math.min(count,start+(position==null?PAGE:PAGE*2));
                    List<Models.MediaItem> page=readPage(spec,loaded,start,end);
                    if(token!=generation)return;
                    if(page.size()!=end-start)continue;
                    Map<String,Integer> sections=MediaSections.counts(db,spec);
                    if(token!=generation)return;
                    String saved=SelectionStore.save(activity,loaded.ids);
                    final int limit=end;
                    final int fallback=location;
                    activity.runOnUiThread(()->{
                        if(!current(token))return;
                        pendingQuery=null;pendingPosition=null;
                        query=spec;index=loaded;selectionToken=saved;total=count;
                        windowStart=start;windowEnd=limit;
                        dateLabel=dateFormat(spec);
                        grid.setFirstWindow(start==0);
                        grid.configure(spec);grid.setSectionCounts(sections);
                        adapter.getSelected().retainAll(loaded.positions.keySet());
                        if(adapter.getSelected().isEmpty())adapter.setSelectionMode(false);
                        adapter.replaceWindow(page);
                        if(position!=null&&position.prefix()>=0&&grid.hasPrefix())
                            grid.restoreAnchor(new long[]{Long.MIN_VALUE,position.prefix(),position.offset()});
                        else if(position!=null&&position.ids().length>0&&!page.isEmpty())
                            grid.restoreAnchor(new long[]{loaded.ids.get(fallback),position.offset()});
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
        String value;
        if(MediaSections.chronological(spec.sort))value=MediaSections.expression(spec.sort);
        else switch(spec.sort){
            case "rating":value="m.rating";break;
            case "size":value="m.size";break;
            case "path":value="m.path,m.volume,m.relative_path,m.name";break;
            default:value="m.name";break;
        }
        SmartRule.Sql where=spec.where(db);
        ScrollIndex result=new ScrollIndex();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.id,"+value+" FROM "+spec.from()
                +" WHERE "+where.where+" ORDER BY "+spec.order(),where.args.toArray(new String[0]))){
            while(rows.moveToNext()){
                if((result.ids.size()&127)==0&&token!=generation)return null;
                long id=rows.getLong(0);
                result.positions.put(id,result.ids.size());
                result.ids.add(id);
                String label=rows.getString(1);
                if("path".equals(spec.sort)&&(label==null||label.isEmpty())&&!rows.isNull(2)&&!rows.isNull(4))
                    label=StoragePaths.media(rows.getString(2),rows.getString(3),rows.getString(4));
                result.labels.add(label);
            }
        }
        return result;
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
            for(int i=offset;i<stop;i++)args.add(Long.toString(source.ids.get(i)));
            String marks=String.join(",",Collections.nCopies(stop-offset,"?"));
            Map<Long,Models.MediaItem> found=new HashMap<>();
            for(Models.MediaItem item:db.rawMedia(select+marks+")",args.toArray(new String[0])))
                found.put(item.id,item);
            for(int i=offset;i<stop;i++){
                Models.MediaItem item=found.get(source.ids.get(i));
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
        if(position<0||position>=index.labels.size())return "";
        String value=index.labels.get(position);
        if(MediaSections.chronological(query.sort)){
            long date=value==null?0:Long.parseLong(value);
            return date>0?dateLabel.format(new Date(date)):"日期未知";
        }
        switch(query.sort){
            case "rating":
                int rating=value==null?0:Integer.parseInt(value);
                return rating==0?"0 · 未评分":rating+" 星";
            case "size":return Ui.size(value==null?0:Long.parseLong(value));
            case "path":return value==null||value.isEmpty()?"文件路径未知":value;
            default:return value==null||value.isEmpty()?"第 "+(position+1)+" 张":value;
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
        if(!index.ids.isEmpty()&&adapter.getSelected().containsAll(index.ids)){
            adapter.setSelectionMode(false);changed.accept(total);
        }else selectAll();
    }
    public void selectAll(){
        if(!initialized||closed||index.ids.isEmpty())return;
        adapter.getSelected().clear();adapter.getSelected().addAll(index.ids);
        adapter.setSelectionMode(true);
        changed.accept(total);
    }
    @Override public void close(){
        closed=true;generation++;
        fastScroll.reset();
        if(grid.fastScroll==fastScroll)grid.fastScroll=null;
        if(grid.pagedGrid==this){grid.pagedGrid=null;adapter.selectionOrder=null;}
        worker.shutdownNow();
    }
}
