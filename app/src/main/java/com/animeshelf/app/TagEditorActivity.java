package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Paint;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

/** One tagging surface for a single image and a batch; all changes stay staged until Save. */
public final class TagEditorActivity extends BaseGalleryActivity {
    static final int REQUEST=7293, ASSIST=7294;
    TagDraft draft;List<Long> ids;ListView list;TagChipAdapter adapter;EditText search;ImageButton save,clear;TextView addTag;HorizontalScrollView strip;
    TextView status;LinearLayout previews;long group,previous;boolean removeOnly,saving,hasGroups;String restored,activeGroupName="";final List<Long> shortcutIds=new ArrayList<>();int groupGeneration;
    static void open(Activity a,List<Long> selection){open(a,selection,0,false);}
    static void open(Activity a,List<Long> selection,long previous,boolean remove){
        if(selection.isEmpty())return;String token=SelectionStore.save(a,new ArrayList<>(new LinkedHashSet<>(selection)));
        a.startActivityForResult(new Intent(a,TagEditorActivity.class).putExtra("selection",token).putExtra("previous",previous).putExtra("remove",remove),REQUEST);
    }
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);try{ids=SelectionStore.read(this,getIntent().getStringExtra("selection"));if(ids.isEmpty())throw new IllegalArgumentException("没有选择图片");}catch(Exception e){Ui.toast(this,SidecarManager.message(e));finish();return;}
        previous=getIntent().getLongExtra("previous",0);removeOnly=getIntent().getBooleanExtra("remove",false);restored=saved==null?null:saved.getString("draft");group=saved==null?getSharedPreferences("display",0).getLong("tagEditorGroup",0):saved.getLong("group",0);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setBackgroundColor(getColor(R.color.toolbar));root.addView(toolbar,new LinearLayout.LayoutParams(-1,Ui.dp(this,56)));
        Button back=Ui.button(this,"←");back.setId(R.id.btnBack);back.setTextColor(android.graphics.Color.WHITE);back.setTextSize(24);back.setContentDescription("返回");toolbar.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,48),-1));back.setOnClickListener(v->onBackPressed());
        search=new EditText(this);search.setId(R.id.tagEditorSearch);search.setSingleLine(true);search.setTextSize(14);search.setTextColor(android.graphics.Color.WHITE);search.setHintTextColor(0xffdce2ff);search.setHint(removeOnly?"查找已有标签":"查找或添加标签");search.setContentDescription(removeOnly?"查找已有标签":"查找或添加标签");search.setPadding(Ui.dp(this,4),0,Ui.dp(this,4),0);search.setMinimumWidth(0);search.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);android.graphics.drawable.Drawable icon=new ToolbarIcons.Icon("search",android.graphics.Color.WHITE);icon.setBounds(0,0,Ui.dp(this,18),Ui.dp(this,18));search.setCompoundDrawables(icon,null,null,null);search.setCompoundDrawablePadding(Ui.dp(this,6));toolbar.addView(search,new LinearLayout.LayoutParams(0,Ui.dp(this,40),1));
        search.setOnEditorActionListener((v,action,event)->{((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        clear=ToolbarIcons.button(this,"close","清空标签搜索",()->search.setText(""));clear.setId(R.id.btnClearTagSearch);clear.setImageDrawable(new ToolbarIcons.Icon("close",android.graphics.Color.WHITE));toolbar.addView(clear,new LinearLayout.LayoutParams(Ui.dp(this,40),Ui.dp(this,48)));clear.setVisibility(View.GONE);
        save=ToolbarIcons.button(this,"check","保存标签",this::commit);save.setId(R.id.btnSaveTags);save.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));save.setEnabled(false);toolbar.addView(save,new LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48)));
        addTag=new TextView(this);addTag.setId(R.id.tagEditorAdd);addTag.setTextColor(getColor(R.color.text));addTag.setTextSize(16);addTag.setGravity(Gravity.CENTER_VERTICAL);addTag.setPadding(Ui.dp(this,16),0,Ui.dp(this,12),0);addTag.setVisibility(View.GONE);addTag.setOnClickListener(v->create());root.addView(addTag,new LinearLayout.LayoutParams(-1,Ui.dp(this,48)));
        strip=new HorizontalScrollView(this);strip.setId(R.id.tagEditorPreview);strip.setHorizontalScrollBarEnabled(false);previews=new LinearLayout(this);previews.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,6),Ui.dp(this,8));strip.addView(previews);root.addView(strip,new LinearLayout.LayoutParams(-1,Ui.dp(this,96)));
        if(BuildConfig.AUTO_TAG&&!removeOnly){Button assist=Ui.button(this,"推荐标签");root.addView(assist);assist.setOnClickListener(v->{
            if(draft==null||saving)return;
            startActivityForResult(new Intent().setClassName(this,"com.animeshelf.app.AssistActivity")
                    .putExtra("selection",getIntent().getStringExtra("selection")),ASSIST);
        });}
        status=Ui.muted(this,"正在读取当前标签…");status.setPadding(Ui.dp(this,14),0,Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        list=new ListView(this);list.setDivider(null);list.setFastScrollEnabled(true);adapter=new TagChipAdapter(this,id->{if(draft!=null&&!saving){draft.toggle(id,removeOnly);rebuild();}},this::chooseGroup,this::sectionMenu);adapter.editColor=this::editColor;list.setAdapter(adapter);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);SettingsUi.chrome(this,root);
        if(saved!=null)search.setText(saved.getString("search",""));updateSearchUi();search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable value){}public void onTextChanged(CharSequence s,int start,int before,int count){rebuild();list.setSelection(0);}});
        list.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{if(r-l!=oldR-oldL)rebuild();});load();
    }
    void editColor(long id){
        if(draft==null||saving||!draft.tags.containsKey(id))return;
        TagColors.edit(this,id,color->{if(alive()&&draft.tags.containsKey(id)){draft.tags.get(id).color=color;rebuild();}});
    }
    boolean alive(){return !isFinishing()&&!isDestroyed();}
    void load(){TaskUi.worker.execute(()->{try{
        AppDatabase db=AppDatabase.get(this);TagDraft loaded=TagDraft.load(db,ids);loaded.restore(restored);List<Models.MediaItem> images=new ArrayList<>();for(long id:ids.subList(0,Math.min(8,ids.size()))){Models.MediaItem image=db.getMedia(id);if(image!=null)images.add(image);}
        runOnUiThread(()->{if(!alive())return;draft=loaded;restored=null;previews.removeAllViews();for(Models.MediaItem image:images){ImageView view=new ImageView(this);view.setScaleType(ImageView.ScaleType.CENTER_CROP);view.setContentDescription(image.name);view.setOnLongClickListener(v->{Ui.toast(this,image.name);return true;});LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80));p.rightMargin=Ui.dp(this,6);previews.addView(view,p);ThumbnailLoader.get(this).load(image,view,240);}if(ids.size()>images.size()){TextView remaining=Ui.muted(this,"其余 "+(ids.size()-images.size())+" 张");remaining.setGravity(Gravity.CENTER);previews.addView(remaining,new LinearLayout.LayoutParams(Ui.dp(this,80),Ui.dp(this,80)));}refreshGroups(group);});
    }catch(Exception error){runOnUiThread(()->{if(alive()){status.setText(SidecarManager.message(error));save.setEnabled(false);}});}});}
    void rebuild(){
        updateSearchUi();
        if(draft==null||saving||!alive())return;
        String text=search.getText().toString().trim();
        List<TagChipAdapter.Chip> all=new ArrayList<>();
        for(long id:draft.candidates(TagGroups.ALL,text))all.add(new TagChipAdapter.Chip(draft,id));
        int width=Math.max(1,(list.getWidth()>0?list.getWidth():getResources().getDisplayMetrics().widthPixels)-Ui.dp(this,18));
        List<TagChipAdapter.Row> rows=new ArrayList<>();
        if(text.isEmpty()){
            List<TagChipAdapter.Chip> current=new ArrayList<>(),quick=new ArrayList<>();
            for(long id:draft.tags.keySet())if(draft.current(id))current.add(new TagChipAdapter.Chip(draft,id));
            for(long id:shortcutIds)if(draft.tags.containsKey(id))quick.add(new TagChipAdapter.Chip(draft,id));
            addSection(rows,"当前标签","current",current,width);
            String title=activeGroupName.isEmpty()?"标签组":"标签组 · "+activeGroupName;
            int groupHeading=rows.size();
            addSection(rows,title,"group",quick,width);
            rows.get(groupHeading).header=title;
            rows.get(groupHeading).groupSelector=hasGroups;
        }
        addSection(rows,text.isEmpty()?"全部标签 ("+all.size()+")":"搜索结果","all",all,width);
        adapter.items(rows);
        status.setVisibility(View.GONE);
        save.setEnabled(draft.dirty());
        save.setAlpha(save.isEnabled()?1f:.4f);
        save.setContentDescription("保存标签，"+ids.size()+" 张图片，"+draft.changes.size()+" 项更改");
    }
    private void addSection(List<TagChipAdapter.Row> rows,String title,String section,List<TagChipAdapter.Chip> chips,int width){
        int layout=getSharedPreferences("display",0).getInt(layoutKey(section),0);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(TagChipStyle.TYPEFACE);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                layout==0?TagChipAdapter.COMPACT_TEXT_SIZE:14,getResources().getDisplayMetrics()));
        int heading=rows.size();
        TagChipAdapter.section(rows,title,chips,width,paint,Ui.dp(this,layout==0?20:24),Ui.dp(this,6),layout);
        rows.get(heading).menuKey=section;
        if("current".equals(section)){
            for(int i=heading+1;i<rows.size();i++)rows.get(i).markDraftChanges=true;
        }
    }
    private String layoutKey(String section){
        if("group".equals(section))return "tagEditorGroupLayout";
        if("current".equals(section))return "tagEditorCurrentLayout";
        return "tagEditorAllLayout";
    }
    void updateSearchUi(){String text=search.getText().toString().trim();clear.setVisibility(search.length()>0?View.VISIBLE:View.GONE);boolean searching=!text.isEmpty();strip.setVisibility(searching?View.GONE:View.VISIBLE);boolean canAdd=draft!=null&&!saving&&!removeOnly&&searching&&!draft.names.containsKey(text);addTag.setVisibility(canAdd?View.VISIBLE:View.GONE);addTag.setText("＋  添加“"+text+"”");addTag.setContentDescription("添加标签："+text);}
    void chooseGroup(View anchor){if(draft==null||saving)return;TagGroupUi.chooseAnnotationGroup(this,anchor,selected->refreshGroups(selected.id));}
    void refreshGroups(long preferred){
        int token=++groupGeneration;TaskUi.worker.execute(()->{try{
            TagGroups store=new TagGroups(AppDatabase.get(this));List<TagGroups.Group> groups=store.groups();TagGroups.Group choice=null;for(TagGroups.Group g:groups)if(g.id==preferred)choice=g;if(choice==null&&!groups.isEmpty())choice=groups.get(0);final TagGroups.Group active=choice;List<Long> ids=active==null?Collections.emptyList():store.shortcuts(active.id);
            runOnUiThread(()->{if(!alive()||token!=groupGeneration)return;group=active==null?0:active.id;activeGroupName=active==null?"":active.name;hasGroups=!groups.isEmpty();shortcutIds.clear();shortcutIds.addAll(ids);getSharedPreferences("display",0).edit().putLong("tagEditorGroup",group).apply();rebuild();});
        }catch(Exception error){runOnUiThread(()->{if(alive()&&token==groupGeneration)Ui.toast(this,SidecarManager.message(error));});}});
    }
    private void applySectionView(String section,int columns,int headerTop){
        getSharedPreferences("display",0).edit().putInt(layoutKey(section),columns).apply();
        rebuild();
        for(int i=0;i<adapter.getCount();i++){
            if(section.equals(adapter.getItem(i).menuKey)){
                list.setSelectionFromTop(i,headerTop-list.getPaddingTop());
                break;
            }
        }
    }
    PopupMenu sectionMenu(String section,View anchor){
        PopupMenu menu=new PopupMenu(this,anchor,Gravity.END);
        boolean groups="group".equals(section);
        if(groups){
            menu.getMenu().add(0,0,0,"创建新组");
            menu.getMenu().add(0,1,1,"编辑此组").setEnabled(group>0);
            menu.getMenu().add(0,2,2,"删除此组").setEnabled(group>0);
        }
        SubMenu views=menu.getMenu().addSubMenu(0,50,3,"视图");
        String[] labels={"流","1列","2列","3列","4列"};
        for(int i=0;i<labels.length;i++)views.add(0,100+i,i,labels[i]);
        int headerTop=anchor.getParent() instanceof View?((View)anchor.getParent()).getTop():0;
        menu.setOnMenuItemClickListener(item->{
            int n=item.getItemId();
            if(n>=100&&n<100+labels.length){
                applySectionView(section,n-100,headerTop);
                return true;
            }
            if(n==50)return false;
            if(groups&&n==0)TagGroupEditor.open(this,0,id->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(id);});
            if(groups&&n==1)TagGroupEditor.open(this,group,id->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(id);});
            if(groups&&n==2){long deleting=group;TagUi.confirm(this,"删除此组","是否删除“"+activeGroupName+"”？标签与图片标注保留。",()->TaskUi.load(this,"删除标签组",()->{new TagGroups(AppDatabase.get(this)).delete(deleting);return true;},done->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(0);}));}return true;
        });menu.show();return menu;
    }
    void create(){if(draft==null||saving)return;if(removeOnly){Ui.toast(this,"移除模式只处理已有标签");return;}String name=search.getText().toString().trim();if(name.isEmpty())TagUi.input(this,"新建标签","标签名称","",this::stage);else stage(name);}
    void stage(String name){
        if(draft==null||saving)return;
        String value=name.trim();if(value.isEmpty()){Ui.toast(this,"请输入标签名");return;}
        TaskUi.load(this,"新建标签",()->{
            AppDatabase db=AppDatabase.get(this);Long existing=draft.names.get(value);
            return db.getTag(existing!=null&&existing>0?existing:db.createTag(value));
        },tag->{if(draft==null)return;draft.register(tag);draft.set(tag.id,TagDraft.ADD);setResult(RESULT_OK);
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            if(search.length()>0)search.setText("");else rebuild();});
    }
    void more(){
        if(draft==null||saving)return;PopupMenu menu=new PopupMenu(this,save);menu.getMenu().add(0,0,0,"选择标签组");if(previous>0)menu.getMenu().add(0,4,1,"复制上一张的标签");
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();if(n==0)chooseGroup(save);if(n==2)bulkInput();if(n==3){draft.changes.clear();rebuild();}if(n==4)TaskUi.load(this,"读取上一张标签",()->AppDatabase.get(this).getTagsForMedia(previous),tags->{for(Models.Tag tag:tags)draft.add(tag.name);rebuild();});return true;});menu.show();
    }
    void bulkInput(){
        LinearLayout body=TagUi.column(this);body.setPadding(Ui.dp(this,16),0,Ui.dp(this,16),Ui.dp(this,8));EditText value=TagUi.field(this,"每行一个标签");value.setSingleLine(false);value.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);value.setMinLines(4);value.setGravity(Gravity.TOP);body.addView(value);
        AlertDialog dialog=TagUi.dialog(this,removeOnly?"批量移除标签":"批量添加标签","内容先加入草稿，点击保存后生效").setView(body).setPositiveButton("加入草稿",null).setNegativeButton("取消",null).create();dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{try{LinkedHashSet<String> names=BatchTagEditor.parse(AppDatabase.get(this),value.getText().toString());if(names.isEmpty())throw new IllegalArgumentException("请输入标签");for(String name:names){if(removeOnly){Long id=draft.names.get(name);if(id!=null)draft.set(id,TagDraft.REMOVE);}else draft.add(name);}dialog.dismiss();rebuild();}catch(Exception error){value.setError(SidecarManager.message(error));}}));dialog.show();
    }
    void commit(){
        if(draft==null||!draft.dirty()||saving)return;saving=true;save.setEnabled(false);
        ProgressDialog dialog=new ProgressDialog(this);dialog.setTitle("保存标签");dialog.setMessage("正在保存到图库…");dialog.setCancelable(false);dialog.setButton(-2,"取消",(d,n)->{});dialog.show();TaskUi.Progress progress=new TaskUi.Progress(this,dialog);dialog.getButton(-2).setOnClickListener(v->{progress.cancelled=true;dialog.setMessage("正在取消，尚未提交的更改将撤回…");});
        TaskUi.worker.execute(()->{try{int count=draft.commit(this,progress);MetadataQueue.changed(this);runOnUiThread(()->{if(alive()){dialog.dismiss();setResult(RESULT_OK);Ui.toast(this,"已保存 "+count+" 张到图库，元数据待手动写入");finish();}});}catch(Exception error){runOnUiThread(()->{if(alive()){dialog.dismiss();saving=false;rebuild();new AlertDialog.Builder(this).setTitle("标签未保存").setMessage(SidecarManager.message(error)).setPositiveButton("继续编辑",null).show();}});}});
    }
    @Override public void onBackPressed(){
        if(saving)return;
        if(draft==null||!draft.dirty()){super.onBackPressed();return;}
        new AlertDialog.Builder(this).setTitle("放弃本次标签更改？")
                .setMessage("未保存的图片标注将放弃；已经新建的标签会保留在图库。")
                .setNegativeButton("继续编辑",null)
                .setPositiveButton("放弃",(dialog,which)->finish()).show();
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putLong("group",group);out.putString("search",search.getText().toString());try{out.putString("draft",draft==null?restored:draft.json());}catch(JSONException ignored){}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){groupGeneration++;super.onDestroy();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==ASSIST&&result==RESULT_OK&&alive()){
            setResult(RESULT_OK);
            try{if(draft!=null)restored=draft.json();}catch(JSONException ignored){}
            draft=null;save.setEnabled(false);load();
        }
    }
}
