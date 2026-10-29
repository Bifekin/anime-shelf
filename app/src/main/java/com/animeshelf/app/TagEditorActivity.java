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
    TagDraft draft;List<Long> ids;ListView list;TagChipAdapter adapter;EditText search;ImageButton save,clear,moreButton;TextView addTag;HorizontalScrollView strip;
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
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setBackgroundColor(getColor(R.color.toolbar));root.addView(toolbar,new LinearLayout.LayoutParams(-1,Ui.dp(this,56)));
        Button back=Ui.button(this,"←");back.setId(R.id.btnBack);back.setTextColor(android.graphics.Color.WHITE);back.setTextSize(24);back.setContentDescription("返回");toolbar.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,48),-1));back.setOnClickListener(v->onBackPressed());
        search=new EditText(this);search.setId(R.id.tagEditorSearch);search.setSingleLine(true);search.setTextSize(14);search.setTextColor(android.graphics.Color.WHITE);search.setHintTextColor(0xffdce2ff);search.setHint(removeOnly?"查找已有标签":"查找或添加标签");search.setContentDescription(removeOnly?"查找已有标签":"查找或添加标签");search.setPadding(Ui.dp(this,4),0,Ui.dp(this,4),0);search.setMinimumWidth(0);search.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);android.graphics.drawable.Drawable icon=new ToolbarIcons.Icon("search",android.graphics.Color.WHITE);icon.setBounds(0,0,Ui.dp(this,18),Ui.dp(this,18));search.setCompoundDrawables(icon,null,null,null);search.setCompoundDrawablePadding(Ui.dp(this,6));toolbar.addView(search,new LinearLayout.LayoutParams(0,Ui.dp(this,40),1));
        search.setOnEditorActionListener((v,action,event)->{((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        clear=ToolbarIcons.button(this,"close","清空标签搜索",()->search.setText(""));clear.setId(R.id.btnClearTagSearch);clear.setImageDrawable(new ToolbarIcons.Icon("close",android.graphics.Color.WHITE));toolbar.addView(clear,new LinearLayout.LayoutParams(Ui.dp(this,40),Ui.dp(this,48)));clear.setVisibility(View.GONE);
        save=ToolbarIcons.button(this,"check","保存标签",this::commit);save.setId(R.id.btnSaveTags);save.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));save.setEnabled(false);toolbar.addView(save,new LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48)));
        moreButton=ToolbarIcons.button(this,"more","标注更多操作",this::more);moreButton.setId(R.id.btnTagEditorMore);moreButton.setImageDrawable(new ToolbarIcons.Icon("more",android.graphics.Color.WHITE));toolbar.addView(moreButton,new LinearLayout.LayoutParams(Ui.dp(this,40),Ui.dp(this,48)));moreButton.setEnabled(false);
        addTag=new TextView(this);addTag.setId(R.id.tagEditorAdd);addTag.setTextColor(getColor(R.color.text));addTag.setTextSize(16);addTag.setGravity(Gravity.CENTER_VERTICAL);addTag.setPadding(Ui.dp(this,16),0,Ui.dp(this,12),0);addTag.setVisibility(View.GONE);addTag.setOnClickListener(v->create());root.addView(addTag,new LinearLayout.LayoutParams(-1,Ui.dp(this,48)));
        strip=new HorizontalScrollView(this);strip.setId(R.id.tagEditorPreview);strip.setHorizontalScrollBarEnabled(false);previews=new LinearLayout(this);previews.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,6),Ui.dp(this,8));strip.addView(previews);root.addView(strip,new LinearLayout.LayoutParams(-1,Ui.dp(this,96)));
        status=Ui.muted(this,"正在读取当前标签…");status.setPadding(Ui.dp(this,14),0,Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        list=new ListView(this);list.setDivider(null);list.setFastScrollEnabled(true);adapter=new TagChipAdapter(this,id->{if(draft!=null&&!saving){draft.toggle(id,removeOnly);rebuild();}},this::chooseGroup);list.setAdapter(adapter);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);Ui.blueChrome(this,root);
        if(saved!=null)search.setText(saved.getString("search",""));updateSearchUi();search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable value){}public void onTextChanged(CharSequence s,int start,int before,int count){generation++;updateSearchUi();handler.removeCallbacks(filter);handler.postDelayed(filter,120);}});
        list.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{if(r-l!=oldR-oldL)rebuild();});load();
    }
    boolean alive(){return !isFinishing()&&!isDestroyed();}
    void load(){TaskUi.worker.execute(()->{try{
        AppDatabase db=AppDatabase.get(this);TagDraft loaded=TagDraft.load(db,ids);loaded.restore(restored);List<Models.MediaItem> images=new ArrayList<>();for(long id:ids.subList(0,Math.min(8,ids.size()))){Models.MediaItem image=db.getMedia(id);if(image!=null)images.add(image);}
        runOnUiThread(()->{if(!alive())return;draft=loaded;boolean found=group<=0;for(TagGroups.Group g:new TagGroups(AppDatabase.get(this)).groups())if(g.id==group)found=true;if(!found){group=TagGroups.ALL;getSharedPreferences("display",0).edit().putLong("tagEditorGroup",group).apply();}restored=null;for(Models.MediaItem image:images){ImageView view=new ImageView(this);view.setScaleType(ImageView.ScaleType.CENTER_CROP);view.setContentDescription(image.name);view.setOnLongClickListener(v->{Ui.toast(this,image.name);return true;});LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80));p.rightMargin=Ui.dp(this,6);previews.addView(view,p);ThumbnailLoader.get(this).load(image,view,240);}if(ids.size()>images.size()){TextView remaining=Ui.muted(this,"其余 "+(ids.size()-images.size())+" 张");remaining.setGravity(Gravity.CENTER);previews.addView(remaining,new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80)));}rebuild();});
    }catch(Exception error){runOnUiThread(()->{if(alive()){status.setText(SidecarManager.message(error));save.setEnabled(false);}});}});}
    void rebuild(){
        if(draft==null||saving||!alive())return;int token=++generation;String text=search.getText().toString();
        List<TagChipAdapter.Chip> current=new ArrayList<>(),quick=new ArrayList<>(),all=new ArrayList<>();
        for(long id:draft.tags.keySet())if(draft.current(id))current.add(new TagChipAdapter.Chip(draft,id));
        if(group!=TagGroups.ALL)for(long id:draft.candidates(group,text))quick.add(new TagChipAdapter.Chip(draft,id));for(long id:draft.candidates(TagGroups.ALL,text))all.add(new TagChipAdapter.Chip(draft,id));
        int width=Math.max(Ui.dp(this,100),(list.getWidth()>0?list.getWidth():getResources().getDisplayMetrics().widthPixels)-Ui.dp(this,24));Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setTextSize(14*getResources().getDisplayMetrics().scaledDensity);String groupName=TagGroupUi.label(this,group);
        status.setVisibility(View.GONE);save.setEnabled(draft.dirty());save.setAlpha(save.isEnabled()?1f:.4f);save.setContentDescription("保存标签，"+ids.size()+" 张图片，"+draft.changes.size()+" 项更改");moreButton.setEnabled(true);updateSearchUi();
        TaskUi.worker.execute(()->{List<TagChipAdapter.Row> rows=new ArrayList<>();
            if(text.trim().isEmpty()){
                TagChipAdapter.section(rows,"当前标签",current,width,paint,Ui.dp(this,24),Ui.dp(this,6));int heading=rows.size();
                TagChipAdapter.section(rows,"标签组 · "+groupName,group==TagGroups.ALL?all:quick,width,paint,Ui.dp(this,24),Ui.dp(this,6));rows.get(heading).groupSelector=true;
                if(group!=TagGroups.ALL)TagChipAdapter.section(rows,"全部标签",all,width,paint,Ui.dp(this,24),Ui.dp(this,6));
            }else TagChipAdapter.section(rows,"搜索结果",all,width,paint,Ui.dp(this,24),Ui.dp(this,6));
            runOnUiThread(()->{if(alive()&&token==generation)adapter.items(rows);});});
    }
    void updateSearchUi(){String text=search.getText().toString().trim();clear.setVisibility(search.length()>0?View.VISIBLE:View.GONE);boolean searching=!text.isEmpty();strip.setVisibility(searching?View.GONE:View.VISIBLE);boolean canAdd=draft!=null&&!saving&&!removeOnly&&searching&&!draft.names.containsKey(text);addTag.setVisibility(canAdd?View.VISIBLE:View.GONE);addTag.setText("＋  添加“"+text+"”");addTag.setContentDescription("添加标签："+text);}
    void chooseGroup(View anchor){if(draft==null||saving)return;TagGroupUi.chooseFilter(this,anchor,group,id->{group=id;getSharedPreferences("display",0).edit().putLong("tagEditorGroup",id).apply();rebuild();});}
    void create(){if(draft==null||saving)return;if(removeOnly){Ui.toast(this,"移除模式只处理已有标签");return;}String name=search.getText().toString().trim();if(name.isEmpty())TagUi.input(this,"新建标签","标签名称","",this::stage);else stage(name);}
    void stage(String name){try{draft.add(name);search.setText("");rebuild();}catch(Exception error){Ui.toast(this,SidecarManager.message(error));}}
    void more(){
        if(draft==null||saving)return;PopupMenu menu=new PopupMenu(this,moreButton);String[] actions={"选择标签组","应用标签模板","批量输入标签","恢复本次更改","复制上一张的标签"};for(int i=0;i<(previous>0?5:4);i++)menu.getMenu().add(0,i,i,actions[i]);
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();if(n==0)chooseGroup(moreButton);if(n==1)template();if(n==2)bulkInput();if(n==3){draft.changes.clear();rebuild();}if(n==4)TaskUi.load(this,"读取上一张标签",()->AppDatabase.get(this).getTagsForMedia(previous),tags->{for(Models.Tag tag:tags)draft.add(tag.name);rebuild();});return true;});menu.show();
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
