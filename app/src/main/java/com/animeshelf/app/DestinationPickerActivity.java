package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import android.text.TextUtils;
import java.util.*;
import java.util.concurrent.*;

/** Explicit destination selection, never a task progress/handler page. */
public final class DestinationPickerActivity extends BaseGalleryActivity {
 static final long SEARCH_DEBOUNCE_MS = 60L;
 private android.widget.CheckBox wholeStack;
 final ExecutorService io=Executors.newSingleThreadExecutor();DestinationFolders catalog;GridView grid;TextView title,note,scope;EditText filter;private MediaBrowseUi browse;LinearLayout crumbs;ImageButton confirm,add,view,search;boolean nested,imagesOnly,creating,busy;String selected,originSelected;boolean originNested;int current=-1,originCurrent=-1,generation,flatView;final ArrayList<String> trail=new ArrayList<>(),originTrail=new ArrayList<>(),temporary=new ArrayList<>();final List<DestinationFolders.Entry> rows=new ArrayList<>();String query="";
 private final FolderArt folderArt=new FolderArt();
 private final android.os.Handler debounceHandler=new android.os.Handler(android.os.Looper.getMainLooper());
 private final Runnable runDebouncedSearch=this::reload;
 final BaseAdapter adapter=new BaseAdapter(){public int getCount(){return rows.size();}public Object getItem(int n){return rows.get(n);}public long getItemId(int n){return n;}public int getViewTypeCount(){return 3;}public int getItemViewType(int n){return creating?2:nested?1:0;}public View getView(int n,View recycled,ViewGroup p){DestinationFolders.Entry e=rows.get(n);if(!nested&&!creating){String detail=e.direct+" 张";if(flatView==1)detail+=" · "+e.libraryPath;View card=CoverCards.collection(DestinationPickerActivity.this,recycled,p,flatView,e.name,detail,e.cover);AlbumSelection.mark(card,e.token.equals(selected));return card;}View card=CoverCards.bind(DestinationPickerActivity.this,recycled,p,creating?1:0,e.name,creating?e.path:e.direct+(e.total>e.direct?"（含子目录 "+e.total+"）":""),e.cover);CoverCards.Holder h=(CoverCards.Holder)card.getTag();if(creating||e.cover==null){h.image.setTag(null);if(h.image.getDrawable()!=folderArt)h.image.setImageDrawable(folderArt);}else h.image.setScaleType(ImageView.ScaleType.CENTER_CROP);if(creating){h.detail.setVisibility(View.GONE);h.image.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(DestinationPickerActivity.this,40),Ui.dp(DestinationPickerActivity.this,40)));card.setLayoutParams(new AbsListView.LayoutParams(-1,Ui.dp(DestinationPickerActivity.this,60)));}return card;}};
 ImageButton button(String icon,String label,Runnable action){ImageButton b=ToolbarIcons.button(this,icon,label,action);b.setImageDrawable(new ToolbarIcons.Icon(icon,Color.WHITE));b.setPadding(Ui.dp(this,8),Ui.dp(this,16),Ui.dp(this,8),Ui.dp(this,16));b.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this,40),Ui.dp(this,56)));return b;}
 @Override public void onCreate(Bundle state){Ui.prepare(this);super.onCreate(state);if(state==null){android.content.SharedPreferences prefs=getSharedPreferences("display",0);nested=prefs.getBoolean("destinationNested",false);imagesOnly=prefs.getBoolean("destinationImagesOnly",false);}if(state!=null){nested=state.getBoolean("nested");imagesOnly=state.getBoolean("imagesOnly");creating=state.getBoolean("creating");selected=state.getString("selected");query=state.getString("query","");current=state.getInt("current",-1);addAll(trail,state.getStringArrayList("trail"));addAll(temporary,state.getStringArrayList("temporary"));originNested=state.getBoolean("originNested");originSelected=state.getString("originSelected");originCurrent=state.getInt("originCurrent",-1);addAll(originTrail,state.getStringArrayList("originTrail"));}
  if("migration".equals(getIntent().getStringExtra("action"))&&state==null){nested=true;imagesOnly=false;}
  LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setFitsSystemWindows(true);LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setBackgroundColor(getColor(R.color.toolbar));bar.addView(button("back","返回",this::onBackPressed));title=new TextView(this);title.setTextColor(Color.WHITE);title.setTextSize(18);title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);bar.addView(title,new LinearLayout.LayoutParams(0,-2,1));search=button("search","搜索文件夹",()->{});confirm=button("check","确认选择",this::confirm);add=button("add","新建文件夹",this::beginCreate);view=button("folder","切换文件夹视图",this::toggleView);bar.addView(search);bar.addView(confirm);bar.addView(add);bar.addView(view);page.addView(bar);
  boolean expanded=state!=null&&state.getBoolean("searchExpanded",!query.isEmpty());
  browse=new MediaBrowseUi(this,title,search,query,expanded,"文件夹","按文件夹名称或路径实时搜索",text->{
   query=text;
   debounceHandler.removeCallbacks(runDebouncedSearch);
   if(text.trim().isEmpty())reload();
   else debounceHandler.postDelayed(runDebouncedSearch,SEARCH_DEBOUNCE_MS);
  });
  filter=browse.input;
  scope=SettingsUi.note(this,"");scope.setBackgroundColor(getColor(R.color.toolbar));scope.setTextColor(0xffe0e5ff);scope.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,8));scope.setGravity(Gravity.RIGHT);scope.setOnClickListener(v->{if(nested&&!creating&&!"migration".equals(getIntent().getStringExtra("action"))){imagesOnly=!imagesOnly;saveView();reload();}});page.addView(scope);
  grid=new GridView(this);grid.setHorizontalSpacing(Ui.dp(this,2));grid.setVerticalSpacing(Ui.dp(this,2));grid.setAdapter(adapter);grid.setOnItemClickListener((p,v,n,id)->{DestinationFolders.Entry e=rows.get(n);if(nested||creating)enter(e.token);else{selected=e.token;adapter.notifyDataSetChanged();render();}});page.addView(grid,new LinearLayout.LayoutParams(-1,0,1));note=SettingsUi.note(this,"正在读取文件夹…");note.setBackgroundColor(getColor(R.color.toolbar));note.setTextColor(0xffe0e5ff);page.addView(note);HorizontalScrollView path=new HorizontalScrollView(this);path.setBackgroundColor(getColor(R.color.toolbar));crumbs=new LinearLayout(this);crumbs.setGravity(Gravity.CENTER_VERTICAL);path.addView(crumbs);page.addView(path);
  int members=getIntent().getIntExtra("stackMembers",0);
  if(members>0){wholeStack=new android.widget.CheckBox(this);wholeStack.setText("整组可见版本（"+members+" 张）");
      wholeStack.setChecked("move".equals(getIntent().getStringExtra("action")));page.addView(wholeStack);}
  setContentView(page);Ui.blueChrome(this,page);
  if("directory".equals(getIntent().getStringExtra("action"))&&state==null){creating=true;nested=true;}
  String previous=state==null?rememberedDestination():null;
  io.execute(()->{try{DestinationFolders found=new DestinationFolders(this);List<String> remembered=rememberedTrail(found,previous);runOnUiThread(()->{if(isDestroyed())return;catalog=found;if(trail.isEmpty()&&!remembered.isEmpty()){trail.addAll(remembered);current=trail.size()-1;}else if(nested&&trail.isEmpty()&&!catalog.roots.isEmpty()){trail.add(catalog.roots.get(0).token);current=0;}reload();});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed())note.setText("无法读取文件夹："+SidecarManager.message(e));});}});
 }
 private String destinationKey(){
  String action=getIntent().getStringExtra("action");
  if("move".equals(action))return "lastMoveDirectory";
  if("copy".equals(action))return "lastCopyDirectory";
  return null;
 }
 private String rememberedDestination(){String key=destinationKey();return key==null?null:getSharedPreferences("display",0).getString(key,null);}
 private List<String> rememberedTrail(DestinationFolders folders,String token){
  if(token==null)return Collections.emptyList();
  try{folders.validate(folders.entry(folders.storage.fromToken(token)));return folders.ancestors(token);}
  catch(StorageAccess.HiddenDestination blocked){
   String key=destinationKey();
   if(key!=null)runOnUiThread(()->{
    SharedPreferences prefs=getSharedPreferences("display",0);
    if(token.equals(prefs.getString(key,null)))prefs.edit().remove(key).apply();
   });
   return Collections.emptyList();
  }
  catch(Exception unavailable){return Collections.emptyList();}
 }
 private void rememberDestination(String token){String key=destinationKey();if(key!=null)getSharedPreferences("display",0).edit().putString(key,token).apply();}
 static void addAll(List<String> to,List<String> from){if(from!=null)to.addAll(from);}
 DestinationFolders.Entry current()throws Exception{return current>=0&&current<trail.size()?catalog.entry(catalog.storage.fromToken(trail.get(current))):null;}
 void enter(String token){if(current+1<trail.size()&&trail.get(current+1).equals(token)){current++;}else{while(trail.size()>current+1)trail.remove(trail.size()-1);trail.add(token);current=trail.size()-1;}selected=null;reload();}
 void jump(int index){current=index;selected=null;reload();}
 void saveView(){getSharedPreferences("display",0).edit().putBoolean("destinationNested",nested).putBoolean("destinationImagesOnly",imagesOnly).apply();}
 void toggleView(){if(catalog==null||busy)return;if(nested){try{DestinationFolders.Entry e=current();selected=e!=null&&catalog.containsFlat(e.token,temporary)?e.token:null;}catch(Exception ignored){}nested=false;}else{nested=true;if(selected!=null){try{trail.clear();trail.addAll(catalog.ancestors(selected));current=trail.size()-1;}catch(Exception error){Ui.toast(this,SidecarManager.message(error));}}else if(trail.isEmpty()&&!catalog.roots.isEmpty()){trail.add(catalog.roots.get(0).token);current=0;}}saveView();reload();}
 void reload(){
  if(catalog==null||isDestroyed())return;
  int token=++generation,at=current;
  String text=query.toLowerCase(Locale.ROOT);
  boolean tree=nested||creating,only=imagesOnly&&!creating;
  ArrayList<String> chain=new ArrayList<>(trail),temp=new ArrayList<>(temporary);
  io.execute(()->{
   try{
    DestinationFolders.Entry open=tree&&at>=0&&at<chain.size()
            ?catalog.entry(catalog.storage.fromToken(chain.get(at))):null;
    List<DestinationFolders.Entry> found=tree
            ?(open==null?new ArrayList<>(catalog.roots):catalog.children(open,only,temp)):catalog.flat(temp);
    found.removeIf(e->!e.name.toLowerCase(Locale.ROOT).contains(text)&&!e.path.toLowerCase(Locale.ROOT).contains(text));
    runOnUiThread(()->{
     if(token!=generation||isDestroyed())return;
     rows.clear();rows.addAll(found);
     if(!tree&&selected!=null&&found.stream().noneMatch(e->e.token.equals(selected)))selected=null;
     if(tree)grid.setNumColumns(creating?1:Math.max(2,Math.min(6,getResources().getConfiguration().screenWidthDp/180)));
     else flatView=CategoryView.FOLDERS.configure(grid);
     adapter.notifyDataSetChanged();render();
    });
   }catch(StorageAccess.HiddenDestination blocked){
    runOnUiThread(()->{
     if(token!=generation||isDestroyed()||at<0||at>=trail.size())return;
     trail.subList(at,trail.size()).clear();
     current=at-1;selected=null;
     reload();
    });
   }catch(Exception error){
    runOnUiThread(()->{
     if(token!=generation||isDestroyed())return;
     rows.clear();adapter.notifyDataSetChanged();render();
     note.setText("目录不可读取："+SidecarManager.message(error));
    });
   }
  });
 }
 void render(){String action=getIntent().getStringExtra("action");title.setText("migration".equals(action)?"选择迁移目录":creating?"选择父文件夹":"move".equals(action)?"移动到":"复制到");add.setVisibility(creating||"migration".equals(action)?View.GONE:View.VISIBLE);view.setVisibility(creating||"migration".equals(action)?View.GONE:View.VISIBLE);view.setImageDrawable(new ToolbarIcons.Icon(nested?"grid":"folder",Color.WHITE));view.setContentDescription(nested?"切换为平铺文件夹":"切换为嵌套文件夹");scope.setText(nested&&!creating?(imagesOnly?"只显示有图像的文件夹":"显示所有文件夹"):(creating?"进入目标父目录后，点击右上角确认":"文件夹 · "+rows.size()));crumbs.removeAllViews();note.setText(selected==null&&!nested?"请选择一个文件夹":"确认后将图片和已有 XMP 一起处理");try{DestinationFolders.Entry active=current();if(nested||creating){TextView roots=crumb("存储",current==-1,()->jump(-1));crumbs.addView(roots);for(int n=0;n<trail.size();n++){final int index=n;DestinationFolders.Entry e=catalog.entry(catalog.storage.fromToken(trail.get(n)));crumbs.addView(crumb(" › "+e.name,n==current,()->jump(index)));}if(active!=null)note.setText("当前目录："+active.path);}else if(selected!=null)note.setText("目标："+catalog.entry(catalog.storage.fromToken(selected)).path);}catch(Exception ignored){}}
 TextView crumb(String text,boolean active,Runnable click){TextView v=new TextView(this);v.setText(text);v.setTextSize(14);v.setTextColor(active?Color.WHITE:0xffa2acd3);v.setPadding(Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12));v.setContentDescription((active?"当前目录：":"跳转到：")+text);v.setOnClickListener(w->click.run());return v;}
 void confirm(){if(catalog==null){Ui.toast(this,"正在读取文件夹，请稍候");return;}if(busy)return;try{DestinationFolders.Entry e=creating||nested?current():selected==null?null:catalog.entry(catalog.storage.fromToken(selected));if(e==null){Ui.toast(this,"请选择一个文件夹");return;}if(creating){nameFolder(e);return;}busy=true;io.execute(()->{try{catalog.validate(e);runOnUiThread(()->{if(!isDestroyed()&&!isFinishing()){rememberDestination(e.token);setResult(RESULT_OK,new Intent().putExtra("directory",e.token)
       .putExtra("wholeStack",wholeStack!=null&&wholeStack.isChecked()));finish();}});}catch(Exception error){runOnUiThread(()->{busy=false;if(!isDestroyed())Ui.toast(this,SidecarManager.message(error));});}});}catch(Exception e){Ui.toast(this,SidecarManager.message(e));}}
 void beginCreate(){if(catalog==null||busy)return;originNested=nested;originSelected=selected;originCurrent=current;originTrail.clear();originTrail.addAll(trail);creating=true;nested=true;if(trail.isEmpty()&&!catalog.roots.isEmpty()){trail.add(catalog.roots.get(0).token);current=0;}if(browse.expanded())browse.toggle();else filter.setText("");reload();}
 boolean standaloneCreate(){return "directory".equals(getIntent().getStringExtra("action"));}
 void cancelCreate(){if(standaloneCreate()){finish();return;}restoreOrigin();reload();}
 void restoreOrigin(){creating=false;nested=originNested;selected=originSelected;current=originCurrent;trail.clear();trail.addAll(originTrail);}
 void nameFolder(DestinationFolders.Entry parent){EditText name=new EditText(this);name.setSingleLine(true);name.setHint("文件夹名称");AlertDialog d=DisplayOptions.plain(new AlertDialog.Builder(this).setTitle("新建文件夹").setMessage("位置："+parent.path).setView(name).setPositiveButton("确定",null).setNegativeButton("取消",(dialog,n)->cancelCreate()).create());d.show();d.getButton(-1).setOnClickListener(v->{if(busy)return;String text=name.getText().toString();busy=true;d.setCancelable(false);d.getButton(-2).setEnabled(false);d.getButton(-1).setEnabled(false);io.execute(()->{try{DestinationFolders.Entry made=catalog.create(parent,text);runOnUiThread(()->{busy=false;if(isDestroyed())return;temporary.add(0,made.token);if(standaloneCreate()){d.dismiss();Ui.toast(this,"新建文件夹成功");finish();return;}restoreOrigin();if(nested){try{trail.clear();trail.addAll(catalog.ancestors(parent.token));current=trail.size()-1;}catch(Exception ignored){trail.clear();trail.add(parent.token);current=0;}}d.dismiss();Ui.toast(this,"新建文件夹成功");reload();grid.setSelection(0);});}catch(Exception e){runOnUiThread(()->{busy=false;if(!isDestroyed()){d.setCancelable(true);d.getButton(-2).setEnabled(true);d.getButton(-1).setEnabled(true);name.setError(SidecarManager.message(e));}});}});});d.setOnCancelListener(dialog->cancelCreate());}
 @Override public void onBackPressed(){if(busy){Ui.toast(this,"正在处理，请稍候");return;}if(browse.expanded()){browse.toggle();}else if(creating){cancelCreate();}else if(nested&&current>=0)jump(current-1);else super.onBackPressed();}
 @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("nested",nested);out.putBoolean("imagesOnly",imagesOnly);out.putBoolean("creating",creating);out.putString("selected",selected);out.putString("query",query);out.putBoolean("searchExpanded",browse.expanded());out.putInt("current",current);out.putStringArrayList("trail",trail);out.putStringArrayList("temporary",temporary);out.putBoolean("originNested",originNested);out.putString("originSelected",originSelected);out.putInt("originCurrent",originCurrent);out.putStringArrayList("originTrail",originTrail);super.onSaveInstanceState(out);}
 @Override protected void onDestroy(){debounceHandler.removeCallbacks(runDebouncedSearch);generation++;io.shutdownNow();super.onDestroy();}
 static final class FolderArt extends Drawable{final Paint p=new Paint(3);public void draw(Canvas c){Rect b=getBounds();float w=Math.min(b.width(),b.height())*.45f,x=b.exactCenterX()-w/2,y=b.exactCenterY()-w*.3f;p.setColor(0xff929292);c.drawRoundRect(x,y,x+w,y+w*.62f,w*.05f,w*.05f,p);c.drawRect(x,y-w*.12f,x+w*.42f,y+w*.08f,p);}public void setAlpha(int a){p.setAlpha(a);}public void setColorFilter(ColorFilter f){p.setColorFilter(f);}public int getOpacity(){return PixelFormat.TRANSLUCENT;}}
}
