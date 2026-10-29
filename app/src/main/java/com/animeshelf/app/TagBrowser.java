package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** F-Stop inspired cover catalog with independent grouping, sorting and presentation. */
public final class TagBrowser extends LinearLayout {
    final Activity activity;final AppDatabase db;final SharedPreferences prefs;final GridView grid;final TagAdapter adapter;
    final TextView count,empty;final Button groupButton;final EditText search;final Handler handler=new Handler(Looper.getMainLooper());
    final Consumer<Long> groupChanged;long group;int generation;boolean disposed;
    final LinearLayout selectionBar;final TextView selectionCount;Runnable selectionChanged=()->{};
    public TagBrowser(Activity a,AppDatabase database,long selected,Consumer<Long> changed){
        this(a,database,selected,"",false,changed);
    }
    public TagBrowser(Activity a,AppDatabase database,long selected,String initialSearch,boolean searchVisible,Consumer<Long> changed){
        super(a);activity=a;db=database;group=selected;groupChanged=changed;prefs=a.getSharedPreferences("display",0);setOrientation(VERTICAL);setBackgroundColor(a.getColor(R.color.ink));
        boolean exists=group<=0;for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)exists=true;if(!exists){group=TagGroups.ALL;changed.accept(group);}
        LinearLayout toolbar=new LinearLayout(a);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setPadding(Ui.dp(a,8),0,Ui.dp(a,4),0);
        groupButton=Ui.button(a,TagGroupUi.label(a,group)+" ▾");groupButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);toolbar.addView(groupButton,new LayoutParams(0,Ui.dp(a,48),1));
        groupButton.setOnClickListener(v->TagGroupUi.chooseFilter(a,group,id->{group=id;changed.accept(id);groupButton.setText(TagGroupUi.label(a,id)+" ▾");reload();}));
        search=new EditText(a);search.setHint("搜索标签或别名");search.setSingleLine(true);search.setTextColor(a.getColor(R.color.text));search.setHintTextColor(a.getColor(R.color.muted));search.setTextSize(15);search.setPadding(Ui.dp(a,16),0,Ui.dp(a,16),0);search.setVisibility(GONE);
        search.setText(initialSearch);search.setVisibility(searchVisible||!initialSearch.isEmpty()?VISIBLE:GONE);addView(toolbar);
        addView(search,new LayoutParams(-1,Ui.dp(a,44)));
        count=Ui.muted(a,"");count.setPadding(Ui.dp(a,16),0,Ui.dp(a,16),Ui.dp(a,8));addView(count);count.setVisibility(GONE);
        selectionBar=new LinearLayout(a);selectionBar.setOrientation(VERTICAL);selectionBar.setBackgroundColor(a.getColor(R.color.surface));selectionCount=Ui.muted(a,"");selectionCount.setPadding(Ui.dp(a,16),Ui.dp(a,8),Ui.dp(a,8),0);selectionBar.addView(selectionCount);
        HorizontalScrollView actions=new HorizontalScrollView(a);actions.setHorizontalScrollBarEnabled(false);LinearLayout buttons=new LinearLayout(a);actions.addView(buttons);selectionBar.addView(actions);addView(selectionBar);selectionBar.setVisibility(GONE);
        FrameLayout frame=new FrameLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));grid.setPadding(Ui.dp(a,2),0,Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);grid.setFastScrollEnabled(true);
        adapter=new TagAdapter(a);grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        action(buttons,"全选当前结果",this::selectVisible);action(buttons,"加入组",()->TagGroupUi.batchMembership(a,adapter.selected,true,this::reload));action(buttons,"移出组",()->TagGroupUi.batchMembership(a,adapter.selected,false,this::reload));action(buttons,"删除标签",()->TagGroupUi.deleteTags(a,adapter.selected,()->{cancelSelection();reload();}));action(buttons,"更多",this::selectedMore);
        action(buttons,"缩略图",()->{if(adapter.selected.size()!=1){Ui.toast(a,"请选择一个标签");return;}Models.Tag tag=db.getTag(adapter.selected.iterator().next());if(tag!=null)CategoryCovers.tagMenu(a,tag,this::reload);});
        empty=Ui.muted(a,"还没有标签\n点右上角菜单新建，或从工具导入已有标注");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));addView(frame,new LayoutParams(-1,0,1));
        grid.setOnItemClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(adapter.selecting){toggle(t.id);return;}LibraryQuery q=new LibraryQuery();if(t.id==0)q.filter="untagged";else{q.mode="tag";q.id=t.id;}a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",t.id==0?"无标签":"# "+t.name));});
        grid.setOnItemLongClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(t.id==0)return false;
            adapter.selecting=true;toggle(t.id);return true;});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int x,int b,int n){}public void onTextChanged(CharSequence s,int x,int before,int n){handler.removeCallbacks(refresh);handler.postDelayed(refresh,130);}public void afterTextChanged(Editable e){}});
        reload();
    }
    final Runnable refresh=this::reload;
    void action(LinearLayout row,String text,Runnable work){Button b=Ui.button(activity,text);String kind=text.contains("删除")?"trash":text.contains("缩略图")?"grid":text.contains("组")?"folder":text.contains("更多")?"edit":"tag";int color=activity.getColor(text.contains("删除")?R.color.menu_danger:R.color.accent);android.graphics.drawable.Drawable icon=new MenuUi.Glyph(kind,color);icon.setBounds(0,0,Ui.dp(activity,17),Ui.dp(activity,17));b.setCompoundDrawables(icon,null,null,null);b.setCompoundDrawablePadding(Ui.dp(activity,6));if(text.contains("删除"))b.setTextColor(color);row.addView(b,new LayoutParams(-2,Ui.dp(activity,48)));b.setOnClickListener(v->work.run());}
    boolean isSelecting(){return adapter.selecting;}
    void toggle(long id){if(id<=0)return;if(!adapter.selected.remove(id))adapter.selected.add(id);updateSelection();}
    void selectVisible(){adapter.selecting=true;for(Models.Tag tag:adapter.items)if(tag.id>0)adapter.selected.add(tag.id);updateSelection();}
    void cancelSelection(){adapter.selecting=false;adapter.selected.clear();updateSelection();}
    void updateSelection(){selectionBar.setVisibility(adapter.selecting?VISIBLE:GONE);selectionCount.setText("已选 "+adapter.selected.size()+" 个标签 · 切换分组或搜索会保留选择");adapter.refreshSelection(grid);selectionChanged.run();}
    void restoreSelection(boolean active,long[] ids){adapter.selecting=active;if(ids!=null)for(long id:ids)if(id>0)adapter.selected.add(id);updateSelection();}
    long[] selectedIds(){return adapter.selected.stream().mapToLong(Long::longValue).toArray();}
    void selectedMore(){
        if(adapter.selected.size()!=1){Ui.toast(activity,"选择一个标签后可编辑名称、别名和封面");return;}
        Models.Tag t=db.getTag(adapter.selected.iterator().next());if(t==null){Ui.toast(activity,"标签已不存在，请刷新");return;}
        MenuUi.show(activity,t.name,"标签资料与封面",new MenuUi.Entry[]{MenuUi.entry("编辑标签与所属组","edit","名称、分组、别名与合并","标签"),MenuUi.entry("更换缩略图","grid","从带有该标签的图片中选择","封面"),MenuUi.entry("恢复自动缩略图","restore","自动使用可用图片","封面")},n->{
            if(n==0)TagGroupUi.tagMenu(activity,t,this::reload);
            if(n==1){LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=t.id;MediaPicker.chooseCover(activity,q,m->CategoryCovers.apply(activity,id->TagCatalog.cover(db,t.id,id),m.id,this::reload));}
            if(n==2)CategoryCovers.apply(activity,id->TagCatalog.cover(db,t.id,id),0,this::reload);
        });
    }
    public void reload(){
        if(disposed)return;int token=++generation;long selected=group;String text=search.getText().toString(),sort=prefs.getString("tagSort","name");boolean asc=prefs.getBoolean("tagAscending",true),untagged=prefs.getBoolean("showUntaggedTag",true);
        int mode=prefs.getInt("tagView",0),columns=mode==0?prefs.getInt("tagColumns",2):1;grid.setNumColumns(columns);adapter.presentation(mode,columns);
        TaskUi.worker.execute(()->{
            try{List<Models.Tag> rows=TagCatalog.load(db,selected,text,sort,asc,untagged);int pending=db.getPendingSuggestionCount();Set<Long> valid=new HashSet<>();try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM tags",null)){while(c.moveToNext())valid.add(c.getLong(0));}
                activity.runOnUiThread(()->{if(disposed||generation!=token||activity.isFinishing())return;adapter.selected.retainAll(valid);adapter.setItems(rows);updateSelection();grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);count.setText((rows.size()-(rows.stream().anyMatch(t->t.id==0)?1:0))+" 个标签"+(pending>0?" · "+pending+" 条导入／规则待确认":""));});
            }catch(Exception error){activity.runOnUiThread(()->{if(!disposed&&token==generation)Ui.toast(activity,SidecarManager.message(error));});}
        });
    }
    public void toggleSearch(){search.setVisibility(search.getVisibility()==VISIBLE?GONE:VISIBLE);android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);if(search.getVisibility()==GONE){search.setText("");keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);}else{search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}}
    void sort(){
        String[] keys={"name","count","created"};int selected=Arrays.asList(keys).indexOf(prefs.getString("tagSort","name"));final int[] choice={Math.max(0,selected)};
        CheckBox ascending=new CheckBox(activity);ascending.setText("升序（取消为降序）");ascending.setChecked(prefs.getBoolean("tagAscending",true));ascending.setPadding(Ui.dp(activity,20),0,0,0);
        MenuUi.polish(TagUi.dialog(activity,"标签排序","选择排序依据与方向").setSingleChoiceItems(new String[]{"名称","媒体文件数量","创建时间"},choice[0],(d,n)->choice[0]=n).setView(ascending)
            .setPositiveButton("应用",(d,n)->{prefs.edit().putString("tagSort",keys[choice[0]]).putBoolean("tagAscending",ascending.isChecked()).apply();reload();}).setNegativeButton("取消",null).show());
    }
    void presentation(){
        MenuUi.polish(TagUi.dialog(activity,"标签展示方式","调整标签封面与排列密度").setSingleChoiceItems(new String[]{"网格视图","列表视图","增强列表视图","大缩略图"},prefs.getInt("tagView",0),(d,n)->{prefs.edit().putInt("tagView",n).apply();d.dismiss();reload();})
            .setNeutralButton("网格列数",(d,n)->MenuUi.polish(TagUi.dialog(activity,"标签网格列数","选择每行显示的标签").setItems(new String[]{"2 列","3 列","4 列"},(x,i)->{prefs.edit().putInt("tagColumns",i+2).apply();reload();}).show())).setNegativeButton("关闭",null).show());
    }
    void more(){
        String[] names={"新建标签","新建标签组","管理标签组","待确认标签",prefs.getBoolean("showUntaggedTag",true)?"隐藏无标签入口":"显示无标签入口",adapter.selecting?"取消多选":"多选标签"};
        String[] hints={"创建标签，稍后用于图片标注","用作品、角色或画师组织标签","编辑成员、名称与模板","审核导入或规则生成的建议","调整标签浏览入口","批量整理标签与分组"};String[] icons={"tag","folder","edit","file","grid","copy"};MenuUi.Entry[] rows=new MenuUi.Entry[names.length];for(int i=0;i<names.length;i++)rows[i]=MenuUi.entry(names[i],icons[i],hints[i],i<3?"创建与管理":"浏览与整理");
        MenuUi.show(activity,"标签操作","标签库与分组管理",rows,n->{
            if(n==0)TagUi.input(activity,"新建标签","标签名","",name->{long id=db.createTag(name);if(id>0){if(group>0)new TagGroups(db).add(group,id);reload();}});
            if(n==1)TagGroupUi.newGroup(activity,id->{group=id;groupChanged.accept(id);groupButton.setText(TagGroupUi.label(activity,id)+" ▾");reload();});
            if(n==2)TagGroupUi.manage(activity,()->{boolean found=group<=0;for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)found=true;if(!found){group=TagGroups.ALL;groupChanged.accept(group);}groupButton.setText(TagGroupUi.label(activity,group)+" ▾");reload();});
            if(n==3)activity.startActivity(new Intent(activity,SuggestionsActivity.class));
            if(n==4){prefs.edit().putBoolean("showUntaggedTag",!prefs.getBoolean("showUntaggedTag",true)).apply();reload();}
            if(n==5){if(adapter.selecting)cancelSelection();else{adapter.selecting=true;updateSelection();}}
        });
    }
    @Override protected void onDetachedFromWindow(){disposed=true;generation++;handler.removeCallbacks(refresh);super.onDetachedFromWindow();}
}
