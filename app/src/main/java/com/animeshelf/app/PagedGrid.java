package com.animeshelf.app;
import android.app.Activity;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

public final class PagedGrid implements AutoCloseable {
    final Activity activity;final AppDatabase db;final MediaAdapter adapter;final MediaGridView grid;
    final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new LinkedBlockingQueue<>());
    final IntConsumer changed;
    public LibraryQuery query=new LibraryQuery();
    public int total;public String selectionToken;private int generation,cursor;private boolean busy,closed,initialized;
    private List<Long> snapshot=new ArrayList<>();
    private final Set<Long> removed=new HashSet<>();
    public PagedGrid(Activity a,MediaGridView grid,MediaAdapter items,IntConsumer callback){
        activity=a;this.grid=grid;db=AppDatabase.get(a);adapter=items;changed=callback;
        grid.setFastScrollEnabled(true);grid.setSmoothScrollbarEnabled(false);
        grid.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){}
            public void onScroll(AbsListView v,int first,int visible,int count){
                if(visible>0&&first+visible>=count-36)more();
            }
        });
    }
    public void load(LibraryQuery q){
        selectionRequest++;selectingAll=false;
        query=q;grid.configure(q);generation++;worker.getQueue().clear();busy=false;initialized=false;total=0;cursor=0;snapshot=new ArrayList<>();removed.clear();selectionToken=null;adapter.setSelectionMode(false);adapter.setItems(new ArrayList<>());changed.accept(0);request(true);
    }
    /** Replace live-filter results together, keeping the displayed query and viewer snapshot in sync. */
    public void filter(LibraryQuery source){
        if(closed)return;
        if(!initialized&&adapter.getCount()==0){load(source);return;}
        selectionRequest++;selectingAll=false;final int token=++generation;
        worker.getQueue().clear();busy=true;initialized=false;
        adapter.setSelectionMode(false);changed.accept(total);
        final LibraryQuery spec=LibraryQuery.parse(source.json());
        worker.execute(()->{
            try{
                List<Long> ids=spec.ids(db);List<Models.MediaItem> page=spec.page(db,0,240);
                Map<String,Integer> sections=MediaSections.counts(db,spec);String saved=SelectionStore.save(activity,ids);
                activity.runOnUiThread(()->{
                    if(closed||token!=generation||activity.isFinishing())return;
                    query=spec;snapshot=ids;selectionToken=saved;cursor=Math.min(240,ids.size());total=ids.size();removed.clear();
                    grid.configure(spec);grid.setSectionCounts(sections);adapter.setSelectionMode(false);adapter.setItems(page);if(!page.isEmpty())grid.setSelection(0);
                    busy=false;initialized=true;changed.accept(total);
                });
            }catch(Exception error){activity.runOnUiThread(()->{if(!closed&&token==generation){busy=false;initialized=true;changed.accept(total);Ui.toast(activity,SidecarManager.message(error));}});}
        });
    }
    private void more(){if(!busy&&!closed&&cursor<snapshot.size())request(false);}
    private void request(boolean reset){
        if(closed||busy)return;busy=true;final int token=generation,offset=reset?0:cursor;
        final LibraryQuery q=LibraryQuery.parse(query.json());
        final List<Long> previous=snapshot;
        worker.execute(()->{
            try{
                List<Long> ids=reset?q.ids(db):previous;
                Map<String,Integer> sections=reset?MediaSections.counts(db,q):null;
                String sourceToken=reset?SelectionStore.save(activity,ids):selectionToken;
                int count=ids.size(),end=Math.min(count,offset+240);
                List<Models.MediaItem> page=new ArrayList<>();
                if(end>offset){
                    List<String> marks=new ArrayList<>(),arguments=new ArrayList<>();
                    for(int i=offset;i<end;i++){marks.add("?");arguments.add(""+ids.get(i));}
                    Map<Long,Models.MediaItem> models=new HashMap<>();
                    for(Models.MediaItem m:db.rawMedia("SELECT * FROM media WHERE id IN("+String.join(",",marks)+")",arguments.toArray(new String[0])))models.put(m.id,m);
                    for(int i=offset;i<end;i++){Models.MediaItem m=models.get(ids.get(i));if(m!=null)page.add(m);}
                }
                activity.runOnUiThread(()->{
                    if(closed||token!=generation||activity.isFinishing())return;
                    snapshot=ids;selectionToken=sourceToken;cursor=end;total=count;initialized=true;if(sections!=null)grid.setSectionCounts(sections);adapter.append(page);busy=false;changed.accept(total);
                });
            }catch(Exception e){activity.runOnUiThread(()->{if(token==generation){busy=false;Ui.toast(activity,SidecarManager.message(e));}});}
        });
    }
    public void refreshVisible(MediaGridView grid){
        if(closed||!initialized)return;
        // A rating/tag/name edit can move an item or change filter membership, even off screen.
        final int token=++generation,limit=Math.max(240,cursor);final long[] anchor=grid.scrollAnchor();
        busy=true;worker.getQueue().clear();LibraryQuery spec=LibraryQuery.parse(query.json());
        worker.execute(()->{
            try{
                List<Long> ids=spec.ids(db);List<Models.MediaItem> page=spec.page(db,0,limit);Map<String,Integer> sections=MediaSections.counts(db,spec);String sourceToken=SelectionStore.save(activity,ids);
                activity.runOnUiThread(()->{if(!closed&&token==generation&&!activity.isFinishing()){
                    Set<Long> selected=new LinkedHashSet<>(adapter.getSelected());selected.retainAll(new HashSet<>(ids));snapshot=ids;selectionToken=sourceToken;cursor=Math.min(limit,ids.size());total=ids.size();removed.clear();
                    grid.setSectionCounts(sections);adapter.setItems(page);adapter.getSelected().addAll(selected);adapter.notifyDataSetChanged();grid.restoreAnchor(anchor);busy=false;changed.accept(total);
                }});
            }catch(Exception e){activity.runOnUiThread(()->{if(!closed&&token==generation){busy=false;Ui.toast(activity,SidecarManager.message(e));}});}
        });
    }
    private boolean selectingAll;private int selectionRequest;
    public void toggleAll(){if(selectingAll||(!snapshot.isEmpty()&&adapter.getSelected().containsAll(snapshot))){selectionRequest++;selectingAll=false;adapter.clearSelection();adapter.setSelectionMode(true);changed.accept(total);}else selectAll();}
    public void selectAll(){
        if(!initialized||closed)return;selectingAll=true;int request=++selectionRequest;adapter.setSelectionMode(true);changed.accept(total);
        final int token=generation;final List<Long> current=snapshot;
        worker.execute(()->{
            List<Long> ids=new ArrayList<>(current);
            activity.runOnUiThread(()->{if(!closed&&token==generation&&request==selectionRequest&&adapter.isSelectionMode()){
                selectingAll=false;
                adapter.setSelectionMode(true);adapter.getSelected().clear();adapter.getSelected().addAll(ids);adapter.getSelected().removeAll(removed);
                adapter.notifyDataSetChanged();changed.accept(total);
            }});
        });
    }
    @Override public void close(){closed=true;generation++;worker.shutdownNow();}
}
