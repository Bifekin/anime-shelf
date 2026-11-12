package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Six rating collections share the existing cover-card presentation. */
final class RatingBrowser extends GridView {
 final Activity a;final List<Models.Album> rows=new ArrayList<>();int generation,mode;
 final BaseAdapter adapter=new BaseAdapter(){public int getCount(){return rows.size();}public Object getItem(int n){return rows.get(n);}public long getItemId(int n){return rows.get(n).id;}public View getView(int n,View old,ViewGroup parent){Models.Album r=rows.get(n);View card=CoverCards.collection(a,old,parent,mode,r.name,r.count+" 张",r.coverUri);((CoverCards.Holder)card.getTag()).name.setTextColor(r.id>0?0xffffd166:(mode==1?a.getColor(R.color.text):android.graphics.Color.WHITE));if(mode==0){CoverCards.Holder h=(CoverCards.Holder)card.getTag();((View)h.name.getParent()).setBackgroundColor(r.id>0?android.graphics.Color.TRANSPARENT:0xa6000000);h.name.setText(r.name);h.name.setGravity(Gravity.CENTER);h.detail.setVisibility(View.GONE);}return card;}};
 RatingBrowser(Activity a){super(a);this.a=a;setHorizontalSpacing(Ui.dp(a,2));setVerticalSpacing(Ui.dp(a,2));setAdapter(adapter);setOnItemClickListener((p,v,n,id)->{Models.Album r=rows.get(n);a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",query((int)r.id).json()).putExtra("title",r.name));});reload();}
 static String label(int rating){if(rating==0)return "未评级";StringBuilder s=new StringBuilder();for(int n=0;n<rating;n++)s.append("★");return s.toString();}
 static LibraryQuery query(int rating){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("rating","eq",""+rating));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();q.categoryCover=true;q.ratingBucket=rating;return q;}
 void reload(){int token=++generation;mode=CategoryView.RATINGS.configure(this);TaskUi.worker.execute(()->{List<Models.Album> found=new ArrayList<>();AppDatabase db=AppDatabase.get(a);for(int n=0;n<6;n++){LibraryQuery q=query(n);Models.Album r=new Models.Album();r.id=n;r.name=label(n);r.count=q.count(db);r.coverUri=CategoryCovers.ratingCover(db,n);found.add(r);}boolean asc=a.getSharedPreferences("display",0).getBoolean("ratingAscending",false);boolean count="count".equals(a.getSharedPreferences("display",0).getString("ratingSort","rating"));found.sort((x,y)->{int c=count?Integer.compare(x.count,y.count):Long.compare(x.id,y.id);if(c==0)c=Long.compare(x.id,y.id);return asc?c:-c;});a.runOnUiThread(()->{if(token!=generation||a.isFinishing())return;rows.clear();rows.addAll(found);adapter.notifyDataSetChanged();});});}
 PopupWindow sort(){return ToolbarChoices.sort(a,a.findViewById(R.id.btnSort),"rating",
         new String[]{"rating","count"},new String[]{"星级","媒体数量"},false,this::reload);}
 PopupWindow presentation(){return CategoryView.RATINGS.show(a,this::reload);}
 @Override protected void onDetachedFromWindow(){generation++;super.onDetachedFromWindow();}
}
