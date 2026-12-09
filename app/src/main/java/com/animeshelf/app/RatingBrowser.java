package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Six rating collections share the existing cover-card presentation. */
final class RatingBrowser extends GridView implements AbsListViewSelectionDrag.TouchHost {
 final Activity a;
 final List<Models.Album> rows=new ArrayList<>();
 final CollectionBookmarkSelection selection;
 final AbsListViewSelectionDrag<String> selectionDrag;
 private SafeFastScrollListView.DragTouchHandler dragTouchHandler;
 private boolean dragCancelDispatched;
 private Set<Integer> pinnedBuckets=Collections.emptySet();
 int generation,mode;
 final BaseAdapter adapter=new BaseAdapter(){
     public int getCount(){return rows.size();}
     public Models.Album getItem(int n){return rows.get(n);}
     public long getItemId(int n){return getItem(n).id;}
     public View getView(int n,View old,ViewGroup parent){
         Models.Album r=getItem(n);
         View card=CoverCards.collection(a,old,parent,mode,r.name,r.count,"",r.coverUri);
         AlbumSelection.mark(card,selection.contains(query((int)r.id)));
         return card;
     }
 };
 RatingBrowser(Activity a){
     super(a);
     this.a=a;
     selection=new CollectionBookmarkSelection(a,adapter::notifyDataSetChanged,new CollectionBookmarkSelection.Callbacks(){
         @Override public boolean isPinned(String key){
             int bucket=bucketFromKey(key);
             return bucket>=0&&pinnedBuckets.contains(bucket);
         }
         @Override public void setPinned(List<String> keys,boolean pin){
             List<Integer> buckets=bucketsFromKeys(keys);
             if(buckets.isEmpty())return;
             TaskUi.notice(a,pin?"置顶":"取消置顶",p->{
                 CategoryCovers.pinRatings(AppDatabase.get(a),buckets,pin);
                 return pin?"已置顶":"已取消置顶";
             },RatingBrowser.this::reload);
         }
         @Override public void resetCovers(List<String> keys){
             List<Integer> buckets=bucketsFromKeys(keys);
             if(buckets.isEmpty())return;
             TaskUi.notice(a,"恢复默认缩略图",p->{
                 AppDatabase db=AppDatabase.get(a);
                 for(int bucket:buckets)CategoryCovers.rating(db,bucket,0);
                 return "已恢复默认缩略图";
             },RatingBrowser.this::reload);
         }
     });
     selectionDrag=new AbsListViewSelectionDrag<>(this,new AbsListViewSelectionDrag.Host<>(){
         @Override public int itemCount(){return rows.size();}
         @Override public String itemKeyAt(int position){return Bookmarks.key(query((int)rows.get(position).id));}
         @Override public boolean isSelectionMode(){return selection.active();}
         @Override public Set<String> selectedKeys(){return selection.selected;}
         @Override public void enterSelectionMode(){selection.enterSelectionMode();}
         @Override public void onSelectionUpdated(){selection.onSelectionUpdated();}
         @Override public void exitSelectionMode(){selection.cancel();}
     });
     selection.setOnExitSelection(selectionDrag::resetAnchor);
     selection.setOnResetAnchor(selectionDrag::resetAnchor);
     setHorizontalSpacing(Ui.dp(a,2));
     setVerticalSpacing(Ui.dp(a,2));
     setAdapter(adapter);
     setOnItemClickListener((p,v,n,id)->{
         Models.Album r=rows.get(n);
         LibraryQuery q=query((int)r.id);
         if(selection.active()){
             selection.toggle(new Bookmarks.Target(r.name,q));
             selectionDrag.tapped(Bookmarks.key(q));
         }else{
             a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",r.name));
         }
     });
     setOnItemLongClickListener((p,v,n,id)->{
         selectionDrag.begin(n);
         return true;
     });
     reload();
 }
 @Override public void setDragTouchHandler(SafeFastScrollListView.DragTouchHandler handler){
     dragTouchHandler=handler;
     dragCancelDispatched=false;
 }
 @Override public boolean dispatchTouchEvent(MotionEvent ev){
     int action=ev.getActionMasked();
     if(action==MotionEvent.ACTION_DOWN)dragCancelDispatched=false;
     if(dragTouchHandler!=null&&dragTouchHandler.onTouch(ev)){
         if(!dragCancelDispatched){
             dragCancelDispatched=true;
             MotionEvent cancel=MotionEvent.obtain(ev);
             cancel.setAction(MotionEvent.ACTION_CANCEL);
             super.dispatchTouchEvent(cancel);
             cancel.recycle();
         }
         if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)dragCancelDispatched=false;
         return true;
     }
     if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)dragCancelDispatched=false;
     return super.dispatchTouchEvent(ev);
 }
 private int bucketFromKey(String key){
     for(int i=0;i<=5;i++){
         if(Bookmarks.key(query(i)).equals(key))return i;
     }
     return -1;
 }
 private List<Integer> bucketsFromKeys(List<String> keys){
     List<Integer> out=new ArrayList<>();
     for(String key:keys){
         int b=bucketFromKey(key);
         if(b>=0)out.add(b);
     }
     return out;
 }
 static String label(int rating){return rating==0?"未评级":rating+" 星";}
 static LibraryQuery query(int rating){
     SmartRule r=new SmartRule();
     r.conditions.add(new SmartRule.Condition("rating","eq",""+rating));
     LibraryQuery q=new LibraryQuery();
     q.mode="smart";
     q.rule=r.toJson();
     q.ratingBucket=rating;
     return q;
 }
 void reload(){
     int token=++generation;
     mode=CategoryView.RATINGS.configure(this);
     TaskUi.interactionWorker.execute(()->{
         List<Models.Album> found=new ArrayList<>(6);
         AppDatabase db=AppDatabase.get(a);
         Set<Integer> pins=CategoryCovers.ratingPins(db);
         List<CategoryCovers.RatingStat> stats=CategoryCovers.loadRatingStats(db);
         for(int i=0,n=stats.size();i<n;i++){
             CategoryCovers.RatingStat st=stats.get(i);
             Models.Album r=new Models.Album();
             r.id=st.rating;
             r.name=label(st.rating);
             r.count=st.count;
             r.coverUri=st.coverUri;
             found.add(r);
         }
         boolean asc=a.getSharedPreferences("display",0).getBoolean("ratingAscending",false);
         boolean count="count".equals(a.getSharedPreferences("display",0).getString("ratingSort","rating"));
         found.sort((x,y)->{
             int pinCmp=Boolean.compare(!pins.contains((int)x.id),!pins.contains((int)y.id));
             if(pinCmp!=0)return pinCmp;
             int c=count?Integer.compare(x.count,y.count):Long.compare(x.id,y.id);
             if(c==0)c=Long.compare(x.id,y.id);
             return asc?c:-c;
         });
         a.runOnUiThread(()->{
             if(token!=generation||a.isFinishing()||a.isDestroyed())return;
             pinnedBuckets=pins;
             rows.clear();
             rows.addAll(found);
             List<Bookmarks.Target> targets=new ArrayList<>(rows.size());
             for(Models.Album r:rows)targets.add(new Bookmarks.Target(r.name,query((int)r.id)));
             selection.rows(targets);
             adapter.notifyDataSetChanged();
         });
     });
 }
 PopupWindow sort(){return ToolbarChoices.sort(a,a.findViewById(R.id.btnSort),"rating",
         new String[]{"rating","count"},new String[]{"星级","媒体数量"},false,this::reload);}
 PopupWindow presentation(){return CategoryView.RATINGS.show(a,this::reload);}
 @Override protected void onDetachedFromWindow(){generation++;super.onDetachedFromWindow();}
}
