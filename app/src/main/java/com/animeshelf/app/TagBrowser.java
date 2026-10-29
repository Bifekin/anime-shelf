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
    TagHeader header;boolean searchExpanded;
    final Consumer<Long> groupChanged;long group;int generation;boolean disposed;
    Runnable selectionChanged=()->{};
    public TagBrowser(Activity a,AppDatabase database,long selected,Consumer<Long> changed){
        this(a,database,selected,"",false,changed);
    }
    public TagBrowser(Activity a,AppDatabase database,long selected,String initialSearch,boolean searchVisible,Consumer<Long> changed){
        super(a);activity=a;db=database;group=selected;groupChanged=changed;prefs=a.getSharedPreferences("display",0);setOrientation(VERTICAL);setBackgroundColor(a.getColor(R.color.ink));
        boolean exists=group<=0;for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)exists=true;if(!exists){group=TagGroups.ALL;changed.accept(group);}
        searchExpanded=searchVisible||!initialSearch.isEmpty();
        groupButton=Ui.button(a,"");groupButton.setAllCaps(false);groupButton.setTextSize(16);groupButton.setTextColor(android.graphics.Color.WHITE);groupButton.setMinWidth(0);groupButton.setMinimumWidth(0);groupButton.setPadding(0,0,0,0);groupButton.setSingleLine(true);groupButton.setEllipsize(android.text.TextUtils.TruncateAt.END);groupButton.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        groupButton.setOnClickListener(v->TagGroupUi.chooseFilter(a,groupButton,group,id->{group=id;changed.accept(id);reload();}));
        search=new EditText(a);search.setHint("筛选标签");search.setContentDescription("实时筛选标签或别名");search.setSingleLine(true);search.setTextColor(android.graphics.Color.WHITE);search.setHintTextColor(0xffdce2ff);search.setTextSize(14);search.setPadding(Ui.dp(a,4),0,Ui.dp(a,4),0);search.setMinimumWidth(0);search.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);search.setText(initialSearch);
        search.setOnEditorActionListener((v,action,event)->{((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        count=Ui.muted(a,"");count.setPadding(Ui.dp(a,16),0,Ui.dp(a,16),Ui.dp(a,8));addView(count);count.setVisibility(GONE);
        FrameLayout frame=new FrameLayout(a);grid=new GridView(a);grid.setHorizontalSpacing(Ui.dp(a,2));grid.setVerticalSpacing(Ui.dp(a,2));grid.setPadding(Ui.dp(a,2),0,Ui.dp(a,2),Ui.dp(a,2));grid.setClipToPadding(false);grid.setFastScrollEnabled(true);
        adapter=new TagAdapter(a);grid.setAdapter(adapter);frame.addView(grid,new FrameLayout.LayoutParams(-1,-1));
        empty=Ui.muted(a,"还没有标签\n点右上角菜单新建，或从工具导入已有标注");empty.setGravity(Gravity.CENTER);frame.addView(empty,new FrameLayout.LayoutParams(-1,-1));addView(frame,new LayoutParams(-1,0,1));
        grid.setOnItemClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(adapter.selecting){toggle(t.id);return;}LibraryQuery q=new LibraryQuery();if(t.id==0)q.filter="untagged";else{q.mode="tag";q.id=t.id;}a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",q.json()).putExtra("title",t.id==0?"无标签":"# "+t.name));});
        grid.setOnItemLongClickListener((parent,v,position,id)->{Models.Tag t=adapter.getItem(position);if(t.id==0)return false;
            adapter.selecting=true;toggle(t.id);return true;});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int x,int b,int n){}public void onTextChanged(CharSequence s,int x,int before,int n){reload();}public void afterTextChanged(Editable e){}});
        reload();
    }
    final Runnable refresh=this::reload;
    void attachHeader(TextView title){header=new TagHeader(activity,this,title);}
    void detachHeader(){if(header!=null)header.detach();}
    boolean searchVisible(){return searchExpanded;}
    boolean isSelecting(){return adapter.selecting;}
    void toggle(long id){if(id<=0)return;if(!adapter.selected.remove(id))adapter.selected.add(id);updateSelection();}
    void selectVisible(){adapter.selecting=true;for(Models.Tag tag:adapter.items)if(tag.id>0)adapter.selected.add(tag.id);updateSelection();}
    void cancelSelection(){adapter.selecting=false;adapter.selected.clear();updateSelection();}
    void updateSelection(){adapter.refreshSelection(grid);if(header!=null)header.render();selectionChanged.run();}
    void restoreSelection(boolean active,long[] ids){adapter.selecting=active;if(ids!=null)for(long id:ids)if(id>0)adapter.selected.add(id);updateSelection();}
    long[] selectedIds(){return adapter.selected.stream().mapToLong(Long::longValue).toArray();}
    void selectedMore(){
        if(adapter.selected.size()!=1){Ui.toast(activity,"选择一个标签后可编辑名称、别名和封面");return;}
        Models.Tag t=db.getTag(adapter.selected.iterator().next());if(t==null){Ui.toast(activity,"标签已不存在，请刷新");return;}
        PopupMenu menu=new PopupMenu(activity,header.selectionMenu);String[] names={"编辑标签与所属组","更换缩略图","恢复自动缩略图"};for(int i=0;i<names.length;i++)menu.getMenu().add(0,i,i,names[i]);menu.setOnMenuItemClickListener(item->{int n=item.getItemId();
            if(n==0)TagGroupUi.tagMenu(activity,t,this::reload);
            if(n==1){LibraryQuery q=new LibraryQuery();q.mode="tag";q.id=t.id;MediaPicker.chooseCover(activity,q,m->CategoryCovers.apply(activity,id->TagCatalog.cover(db,t.id,id),m.id,this::reload));}
            if(n==2)CategoryCovers.apply(activity,id->TagCatalog.cover(db,t.id,id),0,this::reload);return true;
        });menu.show();
    }
    PopupMenu selectedMenu(){
        PopupMenu menu=new PopupMenu(activity,header.selectionMenu);String[] names={"全选标签","加入组","移出组","删除标签","更多","缩略图"};for(int i=0;i<names.length;i++)menu.getMenu().add(0,i,i,names[i]).setEnabled(i==0?adapter.items.stream().anyMatch(t->t.id>0):i>=4?adapter.selected.size()==1:!adapter.selected.isEmpty());
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();
            if(n==0)selectVisible();
            if(n==1||n==2)TagGroupUi.batchMembership(activity,adapter.selected,n==1,this::reload);
            if(n==3)TagGroupUi.deleteTags(activity,adapter.selected,()->{cancelSelection();reload();});
            if(n==4)selectedMore();
            if(n==5){Models.Tag tag=db.getTag(adapter.selected.iterator().next());if(tag!=null)CategoryCovers.tagMenu(activity,tag,this::reload);}return true;
        });menu.show();return menu;
    }
    public void reload(){
        if(disposed)return;boolean found=group<=0;for(TagGroups.Group g:new TagGroups(db).groups())if(g.id==group)found=true;if(!found){group=TagGroups.ALL;groupChanged.accept(group);}if(header!=null)header.render();int token=++generation;long selected=group;String text=search.getText().toString(),sort=prefs.getString("tagSort","name");boolean asc=prefs.getBoolean("tagAscending",true),untagged=prefs.getBoolean("showUntaggedTag",true);
        int mode=prefs.getInt("tagView",0),columns=mode==0?prefs.getInt("tagColumns",2):1;grid.setNumColumns(columns);adapter.presentation(mode,columns);
        TaskUi.worker.execute(()->{
            try{List<Models.Tag> rows=TagCatalog.load(db,selected,text,sort,asc,untagged);int pending=db.getPendingSuggestionCount();Set<Long> valid=new HashSet<>();try(android.database.Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM tags",null)){while(c.moveToNext())valid.add(c.getLong(0));}
                activity.runOnUiThread(()->{if(disposed||generation!=token||activity.isFinishing())return;adapter.selected.retainAll(valid);adapter.setItems(rows);updateSelection();grid.setVisibility(rows.isEmpty()?GONE:VISIBLE);empty.setVisibility(rows.isEmpty()?VISIBLE:GONE);empty.setText(!text.isEmpty()?"没有匹配的标签":selected==TagGroups.ALL?"还没有标签\n点右上角菜单进入标签管理新建":"当前标签组还没有标签\n可在标签组管理中添加成员");count.setText((rows.size()-(rows.stream().anyMatch(t->t.id==0)?1:0))+" 个标签"+(pending>0?" · "+pending+" 条导入／规则待确认":""));});
            }catch(Exception error){activity.runOnUiThread(()->{if(!disposed&&token==generation)Ui.toast(activity,SidecarManager.message(error));});}
        });
    }
    public void toggleSearch(){searchExpanded=!searchExpanded;if(header!=null)header.render();android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);if(!searchExpanded){search.setText("");keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();}else{search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}}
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
    PopupMenu more(){
        PopupMenu menu=new PopupMenu(activity,activity.findViewById(R.id.topBadge));String[] names={"标签管理","标签组管理","待确认标签",prefs.getBoolean("showUntaggedTag",true)?"隐藏无标签入口":"显示无标签入口",adapter.selecting?"取消多选":"多选标签"};
        for(int i=0;i<names.length;i++)menu.getMenu().add(0,i,i,names[i]);
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();
            if(n==0)TagManagementActivity.open(activity,false);
            if(n==1)TagGroupUi.manage(activity,this::reload);
            if(n==2)activity.startActivity(new Intent(activity,SuggestionsActivity.class));
            if(n==3){prefs.edit().putBoolean("showUntaggedTag",!prefs.getBoolean("showUntaggedTag",true)).apply();reload();}
            if(n==4){if(adapter.selecting)cancelSelection();else{adapter.selecting=true;updateSelection();}}return true;
        });menu.show();return menu;
    }
    @Override protected void onDetachedFromWindow(){detachHeader();disposed=true;generation++;handler.removeCallbacks(refresh);super.onDetachedFromWindow();}
}
