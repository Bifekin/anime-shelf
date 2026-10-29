package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Paint;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

/** One tagging surface for a single image and a batch; all changes stay staged until Save. */
public final class TagEditorActivity extends BaseGalleryActivity {
    static final int REQUEST=7293;
    TagDraft draft;List<Long> ids;ListView list;TagChipAdapter adapter;EditText search;Button groupButton,save;
    TextView status;LinearLayout previews;long group,previous;boolean removeOnly,saving;int generation;String restored;
    final Handler handler=new Handler(Looper.getMainLooper());final Runnable filter=this::rebuild;
    static void open(Activity a,List<Long> selection){open(a,selection,0,false);}
    static void open(Activity a,List<Long> selection,long previous,boolean remove){
        if(selection.isEmpty())return;String token=SelectionStore.save(a,new ArrayList<>(new LinkedHashSet<>(selection)));
        a.startActivityForResult(new Intent(a,TagEditorActivity.class).putExtra("selection",token).putExtra("previous",previous).putExtra("remove",remove),REQUEST);
    }
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);try{ids=SelectionStore.read(this,getIntent().getStringExtra("selection"));if(ids.isEmpty())throw new IllegalArgumentException("没有选择图片");}catch(Exception e){Ui.toast(this,SidecarManager.message(e));finish();return;}
        previous=getIntent().getLongExtra("previous",0);removeOnly=getIntent().getBooleanExtra("remove",false);restored=saved==null?null:saved.getString("draft");group=saved==null?getSharedPreferences("display",0).getLong("tagEditorGroup",TagGroups.ALL):saved.getLong("group",TagGroups.ALL);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));
        LinearLayout toolbar=Ui.toolbar(this,removeOnly?"移除标签 · "+ids.size()+" 张":"标注标签 · "+ids.size()+" 张","保存",this::commit);((Button)toolbar.getChildAt(0)).setOnClickListener(v->onBackPressed());save=(Button)toolbar.getChildAt(toolbar.getChildCount()-1);save.setEnabled(false);root.addView(toolbar);
        LinearLayout query=new LinearLayout(this);query.setOrientation(LinearLayout.HORIZONTAL);query.setGravity(Gravity.CENTER_VERTICAL);query.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,4),0);search=TagUi.field(this,"查找标签或别名");query.addView(search,new LinearLayout.LayoutParams(0,Ui.dp(this,46),1));Button create=Ui.button(this,"新建");create.setTextColor(getColor(R.color.accent));create.setOnClickListener(v->create());query.addView(create,new LinearLayout.LayoutParams(-2,Ui.dp(this,48)));root.addView(query);
        HorizontalScrollView strip=new HorizontalScrollView(this);strip.setHorizontalScrollBarEnabled(false);previews=new LinearLayout(this);previews.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,6),Ui.dp(this,8));strip.addView(previews);root.addView(strip,new LinearLayout.LayoutParams(-1,Ui.dp(this,96)));
        LinearLayout tools=new LinearLayout(this);tools.setOrientation(LinearLayout.HORIZONTAL);tools.setPadding(Ui.dp(this,6),0,Ui.dp(this,6),0);groupButton=Ui.button(this,"快捷组："+TagGroupUi.label(this,group)+" ▾");tools.addView(groupButton,new LinearLayout.LayoutParams(0,Ui.dp(this,44),1));groupButton.setOnClickListener(v->TagGroupUi.chooseFilter(this,group,id->{group=id;getSharedPreferences("display",0).edit().putLong("tagEditorGroup",id).apply();groupButton.setText("快捷组："+TagGroupUi.label(this,id)+" ▾");rebuild();}));android.widget.ImageButton more=new android.widget.ImageButton(this);more.setImageDrawable(new ToolbarIcons.Icon("more",getColor(R.color.accent)));more.setBackgroundColor(android.graphics.Color.TRANSPARENT);more.setPadding(Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,12));more.setContentDescription("标注更多操作");more.setOnClickListener(v->more());tools.addView(more,new LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48)));root.addView(tools);
        status=Ui.muted(this,"正在读取当前标签…");status.setPadding(Ui.dp(this,14),0,Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        list=new ListView(this);list.setDivider(null);list.setFastScrollEnabled(true);adapter=new TagChipAdapter(this,id->{if(draft!=null&&!saving){draft.toggle(id,removeOnly);rebuild();}});list.setAdapter(adapter);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);Ui.blueChrome(this,root);
        if(saved!=null)search.setText(saved.getString("search",""));search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable value){}public void onTextChanged(CharSequence s,int start,int before,int count){generation++;handler.removeCallbacks(filter);handler.postDelayed(filter,120);}});
        list.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{if(r-l!=oldR-oldL)rebuild();});load();
    }
    boolean alive(){return !isFinishing()&&!isDestroyed();}
    void load(){TaskUi.worker.execute(()->{try{
        AppDatabase db=AppDatabase.get(this);TagDraft loaded=TagDraft.load(db,ids);loaded.restore(restored);List<Models.MediaItem> images=new ArrayList<>();for(long id:ids.subList(0,Math.min(8,ids.size()))){Models.MediaItem image=db.getMedia(id);if(image!=null)images.add(image);}
        runOnUiThread(()->{if(!alive())return;draft=loaded;restored=null;for(Models.MediaItem image:images){ImageView view=new ImageView(this);view.setScaleType(ImageView.ScaleType.CENTER_CROP);view.setContentDescription(image.name);view.setOnLongClickListener(v->{Ui.toast(this,image.name);return true;});LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80));p.rightMargin=Ui.dp(this,6);previews.addView(view,p);ThumbnailLoader.get(this).load(image,view,240);}if(ids.size()>images.size()){TextView remaining=Ui.muted(this,"其余 "+(ids.size()-images.size())+" 张");remaining.setGravity(Gravity.CENTER);previews.addView(remaining,new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80)));}rebuild();});
    }catch(Exception error){runOnUiThread(()->{if(alive()){status.setText(SidecarManager.message(error));save.setEnabled(false);}});}});}
    void rebuild(){
        if(draft==null||saving||!alive())return;int token=++generation;String text=search.getText().toString();
        List<TagChipAdapter.Chip> current=new ArrayList<>(),quick=new ArrayList<>(),all=new ArrayList<>();
        for(long id:draft.tags.keySet())if(draft.original(id)>0||draft.changes.getOrDefault(id,0)==TagDraft.ADD)current.add(new TagChipAdapter.Chip(draft,id));
        if(group!=TagGroups.ALL)for(long id:draft.candidates(group,text))quick.add(new TagChipAdapter.Chip(draft,id));for(long id:draft.candidates(TagGroups.ALL,text))all.add(new TagChipAdapter.Chip(draft,id));
        int width=Math.max(Ui.dp(this,100),(list.getWidth()>0?list.getWidth():getResources().getDisplayMetrics().widthPixels)-Ui.dp(this,24));Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setTextSize(14*getResources().getDisplayMetrics().scaledDensity);String groupName=TagGroupUi.label(this,group);
        status.setText((draft.dirty()?"待保存 "+draft.changes.size()+" 个标签更改 · ":"")+(removeOnly?"点击已有标签移除；未操作的保持原样":"蓝色：全部 · 棕色：部分 · 边框：未添加 · 红色：待移除"));save.setEnabled(draft.dirty());
        TaskUi.worker.execute(()->{List<TagChipAdapter.Row> rows=new ArrayList<>();TagChipAdapter.section(rows,"当前标签",current,width,paint,Ui.dp(this,24),Ui.dp(this,6));if(group!=TagGroups.ALL)TagChipAdapter.section(rows,groupName,quick,width,paint,Ui.dp(this,24),Ui.dp(this,6));TagChipAdapter.section(rows,text.trim().isEmpty()?"全部标签":"搜索结果",all,width,paint,Ui.dp(this,24),Ui.dp(this,6));runOnUiThread(()->{if(alive()&&token==generation)adapter.items(rows);});});
    }
    void create(){if(draft==null||saving)return;if(removeOnly){Ui.toast(this,"移除模式只处理已有标签");return;}String name=search.getText().toString().trim();if(name.isEmpty())TagUi.input(this,"新建标签","标签名称","",this::stage);else stage(name);}
    void stage(String name){try{draft.add(name);search.setText("");rebuild();}catch(Exception error){Ui.toast(this,SidecarManager.message(error));}}
    void more(){
        if(draft==null||saving)return;List<String> actions=new ArrayList<>(Arrays.asList("应用标签模板","批量输入标签","恢复本次更改"));if(previous>0)actions.add("复制上一张的标签");
        List<MenuUi.Entry> rows=new ArrayList<>();rows.add(MenuUi.entry(actions.get(0),"tag","把常用组合加入本次草稿","快捷标注"));rows.add(MenuUi.entry(actions.get(1),"edit","每行一个标签，一次添加多个","快捷标注"));rows.add(MenuUi.entry(actions.get(2),"restore","撤回本页尚未保存的更改","草稿"));if(previous>0)rows.add(MenuUi.entry(actions.get(3),"copy","沿用上一张图片的标签","快捷标注"));
        MenuUi.show(this,"标注操作","更改先进入草稿，保存后写入图库",rows.toArray(new MenuUi.Entry[0]),n->{
            if(n==0)template();if(n==1)bulkInput();
            if(n==2){draft.changes.clear();rebuild();}if(n==3)TaskUi.load(this,"读取上一张标签",()->AppDatabase.get(this).getTagsForMedia(previous),tags->{for(Models.Tag tag:tags)draft.add(tag.name);rebuild();});
        });
    }
    void bulkInput(){
        LinearLayout body=TagUi.column(this);body.setPadding(Ui.dp(this,16),0,Ui.dp(this,16),Ui.dp(this,8));EditText value=TagUi.field(this,"每行一个标签");value.setSingleLine(false);value.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);value.setMinLines(4);value.setGravity(Gravity.TOP);body.addView(value);
        AlertDialog dialog=TagUi.dialog(this,removeOnly?"批量移除标签":"批量添加标签","内容先加入草稿，点击保存后生效").setView(body).setPositiveButton("加入草稿",null).setNegativeButton("取消",null).create();dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{try{LinkedHashSet<String> names=BatchTagEditor.parse(AppDatabase.get(this),value.getText().toString());if(names.isEmpty())throw new IllegalArgumentException("请输入标签");for(String name:names){if(removeOnly){Long id=draft.names.get(name);if(id!=null)draft.set(id,TagDraft.REMOVE);}else draft.add(name);}dialog.dismiss();rebuild();}catch(Exception error){value.setError(SidecarManager.message(error));}}));dialog.show();MenuUi.polish(dialog);
    }
    void template(){
        List<String> names=new ArrayList<>(),values=new ArrayList<>();try(Cursor q=AppDatabase.get(this).getReadableDatabase().rawQuery("SELECT name,tags FROM templates ORDER BY name",null)){while(q.moveToNext()){names.add(q.getString(0));values.add(q.getString(1));}}
        if(names.isEmpty()){Ui.toast(this,"还没有标签模板，可在工具中新建");return;}List<TagUi.Choice> rows=new ArrayList<>();for(int i=0;i<names.size();i++)rows.add(new TagUi.Choice(i,names.get(i),"标签模板","copy"));new TagUi.Chooser(this,"选择标签模板","套用后可继续调整草稿",rows,Collections.emptySet(),false,null,selected->{try{JSONArray tags=new JSONArray(values.get(selected.iterator().next().intValue()));for(int i=0;i<tags.length();i++){String name=tags.getString(i);if(removeOnly){Long id=draft.names.get(name);if(id!=null)draft.set(id,TagDraft.REMOVE);}else draft.add(name);}rebuild();}catch(Exception error){Ui.toast(this,SidecarManager.message(error));}},null,null).show();
    }
    void commit(){
        if(draft==null||!draft.dirty()||saving)return;saving=true;save.setEnabled(false);generation++;handler.removeCallbacks(filter);
        ProgressDialog dialog=new ProgressDialog(this);dialog.setTitle("保存标签");dialog.setMessage("正在保存到图库…");dialog.setCancelable(false);dialog.setButton(-2,"取消",(d,n)->{});dialog.show();TaskUi.Progress progress=new TaskUi.Progress(this,dialog);dialog.getButton(-2).setOnClickListener(v->{progress.cancelled=true;dialog.setMessage("正在取消，尚未提交的更改将撤回…");});
        TaskUi.worker.execute(()->{try{int count=draft.commit(this,progress);MetadataQueue.changed(this);runOnUiThread(()->{if(alive()){dialog.dismiss();setResult(RESULT_OK);Ui.toast(this,"已保存 "+count+" 张到图库，元数据待手动写入");finish();}});}catch(Exception error){runOnUiThread(()->{if(alive()){dialog.dismiss();saving=false;rebuild();new AlertDialog.Builder(this).setTitle("标签未保存").setMessage(SidecarManager.message(error)).setPositiveButton("继续编辑",null).show();}});}});
    }
    @Override public void onBackPressed(){if(saving)return;if(draft!=null&&draft.dirty())MenuUi.polish(TagUi.dialog(this,"放弃本次标签更改？","草稿尚未保存到图库").setMessage("图片的原有标签保持不变，新建的草稿标签也不会写入图库。 ").setPositiveButton("放弃",(d,n)->finish()).setNegativeButton("继续编辑",null).show());else super.onBackPressed();}
    @Override protected void onSaveInstanceState(Bundle out){out.putLong("group",group);out.putString("search",search.getText().toString());try{out.putString("draft",draft==null?restored:draft.json());}catch(JSONException ignored){}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){generation++;handler.removeCallbacks(filter);super.onDestroy();}
}
