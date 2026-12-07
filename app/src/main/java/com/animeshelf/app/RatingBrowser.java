package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Six rating collections share the existing cover-card presentation. */
final class RatingBrowser extends GridView {
 final Activity a;
 final List<Models.Album> rows=new ArrayList<>();
 final CollectionBookmarkSelection selection;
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
     selection=new CollectionBookmarkSelection(a,adapter::notifyDataSetChanged);
     setHorizontalSpacing(Ui.dp(a,2));
     setVerticalSpacing(Ui.dp(a,2));
     setAdapter(adapter);
     setOnItemClickListener((p,v,n,id)->{
         Models.Album r=rows.get(n);
         LibraryQuery q=query((int)r.id);
         if(selection.active())selection.toggle(new Bookmarks.Target(r.name,q));
         else a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",r.name));
     });
     setOnItemLongClickListener((p,v,n,id)->{
         Models.Album r=rows.get(n);
         selection.toggle(new Bookmarks.Target(r.name,query((int)r.id)));
         return true;
     });
     reload();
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
             int c=count?Integer.compare(x.count,y.count):Long.compare(x.id,y.id);
             if(c==0)c=Long.compare(x.id,y.id);
             return asc?c:-c;
         });
         a.runOnUiThread(()->{
             if(token!=generation||a.isFinishing()||a.isDestroyed())return;
             rows.clear();
             rows.addAll(found);
             adapter.notifyDataSetChanged();
         });
     });
 }
 PopupWindow sort(){return ToolbarChoices.sort(a,a.findViewById(R.id.btnSort),"rating",
         new String[]{"rating","count"},new String[]{"星级","媒体数量"},false,this::reload);}
 PopupWindow presentation(){return CategoryView.RATINGS.show(a,this::reload);}
 @Override protected void onDetachedFromWindow(){generation++;super.onDetachedFromWindow();}
}
