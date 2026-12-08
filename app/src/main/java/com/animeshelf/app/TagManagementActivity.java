package com.animeshelf.app;

import android.content.Intent;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Shared, recycled management rows for tags and organizational groups. */
public final class TagManagementActivity extends BaseGalleryActivity {
    boolean groups;AppDatabase db;ListView list;TextView empty;final List<Row> rows=new ArrayList<>();int generation;
    static final class Row {long id;String name;int count,color;}
    public static void open(android.app.Activity a,boolean groups){a.startActivity(new Intent(a,TagManagementActivity.class).putExtra("groups",groups));}
    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);groups=getIntent().getBooleanExtra("groups",false);db=AppDatabase.get(this);
        LinearLayout root=TagUi.column(this);root.setBackgroundColor(getColor(R.color.ink));root.setFitsSystemWindows(true);setContentView(root);Ui.blueChrome(this,root);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.setBackgroundColor(getColor(R.color.toolbar));root.addView(top,new LinearLayout.LayoutParams(-1,Ui.dp(this,56)));
        TextView back=new TextView(this);back.setText("←");back.setTextColor(android.graphics.Color.WHITE);back.setTextSize(24);back.setGravity(Gravity.CENTER);back.setContentDescription("返回");top.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,48),-1));back.setOnClickListener(v->finish());
        TextView title=new TextView(this);title.setId(R.id.title);title.setText(groups?"标签组管理":"标签管理");title.setTextColor(android.graphics.Color.WHITE);title.setTextSize(18);top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton add=ToolbarIcons.button(this,"more","更多操作",()->{PopupMenu menu=new PopupMenu(this,top.getChildAt(2));menu.getMenu().add(groups?"新建标签组":"新建标签").setOnMenuItemClickListener(item->{if(groups)TagGroupUi.newGroup(this,id->changed());else TagUi.input(this,"新建标签","标签名","",name->TaskUi.notice(this,"新建标签",p->{String clean=name==null?"":name.trim();if(clean.isEmpty())throw new IllegalArgumentException("标签名称不能为空");try(android.database.Cursor existing=db.getReadableDatabase().rawQuery("SELECT 1 FROM tags WHERE name=? UNION SELECT 1 FROM tag_aliases WHERE alias=? LIMIT 1",new String[]{clean,clean})){if(existing.moveToFirst())throw new IllegalArgumentException("名称已被标签或别名使用");}if(db.createTag(clean)<=0)throw new IllegalArgumentException("无法创建标签");return "已新建标签";},this::changed));return true;});menu.show();});top.addView(add);
        FrameLayout area=new FrameLayout(this);root.addView(area,new LinearLayout.LayoutParams(-1,0,1));list=new SafeFastScrollListView(this);list.setId(android.R.id.list);list.setDivider(new android.graphics.drawable.ColorDrawable(getColor(R.color.line)));list.setDividerHeight(Ui.dp(this,1));list.setFastScrollEnabled(true);list.setAdapter(adapter);area.addView(list);
        empty=Ui.muted(this,groups?"还没有标签组，点右上角菜单新建":"还没有标签，点右上角菜单新建");empty.setGravity(Gravity.CENTER);area.addView(empty,new FrameLayout.LayoutParams(-1,-1));list.setEmptyView(empty);
    }
    @Override protected void onResume(){super.onResume();reload();}
    @Override protected void onFilesChanged(){reload();}
    void reload(){int token=++generation;TaskUi.interactionWorker.execute(()->{List<Row> data=new ArrayList<>();
        if(groups){for(TagGroups.Group g:new TagGroups(db).groups()){Row row=new Row();row.id=g.id;row.name=g.name;row.count=g.count;data.add(row);}}
        else for(Models.Tag t:new TagGroups(db).tags(TagGroups.ALL,"",0)){Row row=new Row();row.id=t.id;row.name=t.name;row.count=t.count;row.color=t.color;data.add(row);}
        runOnUiThread(()->{if(token!=generation||isFinishing()||isDestroyed())return;rows.clear();rows.addAll(data);adapter.notifyDataSetChanged();});
    });}
    void changed(){sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));MetadataQueue.changed(this);reload();}
    void edit(Row row){
        if(groups){TagGroupEditor.open(this,row.id,id->changed());return;}
        TagUi.input(this,"重命名标签","新名称",row.name,name->TaskUi.notice(this,"重命名标签",p->{if(!db.renameTag(row.id,name))throw new IllegalArgumentException("名称已被标签或别名使用，或记录已变化");return "已重命名标签";},this::changed));
    }
    void remove(Row row){TagUi.confirm(this,groups?"删除标签组":"删除标签",groups?"删除“"+row.name+"”的分组关系，保留标签和图片标注。":"从所有图片和标签组移除“"+row.name+"”，保留图片。相关图片将进入更新元数据，手动保存时才会写入 XMP。",()->TaskUi.notice(this,groups?"删除标签组":"删除标签",p->{if(groups)new TagGroups(db).delete(row.id);else db.deleteTag(row.id);return groups?"已删除标签组":"已删除标签";},this::changed));}
    final BaseAdapter adapter=new BaseAdapter(){
        public int getCount(){return rows.size();}public Row getItem(int n){return rows.get(n);}public long getItemId(int n){return getItem(n).id;}
        public View getView(int n,View recycled,ViewGroup parent){Holder h=recycled!=null?(Holder)recycled.getTag():null;
            if(h==null){h=new Holder();h.row=new LinearLayout(TagManagementActivity.this);h.row.setGravity(Gravity.CENTER_VERTICAL);h.row.setPadding(Ui.dp(TagManagementActivity.this,12),0,Ui.dp(TagManagementActivity.this,SafeFastScrollListView.FAST_SCROLL_GUTTER_DP),0);h.row.setMinimumHeight(Ui.dp(TagManagementActivity.this,64));LinearLayout words=TagUi.column(TagManagementActivity.this);h.row.addView(words,new LinearLayout.LayoutParams(0,-2,1));h.name=Ui.muted(TagManagementActivity.this,"");h.name.setTextSize(16);h.name.setMaxLines(2);h.name.setEllipsize(android.text.TextUtils.TruncateAt.END);words.addView(h.name);h.count=Ui.muted(TagManagementActivity.this,"");h.count.setPadding(0,Ui.dp(TagManagementActivity.this,3),0,0);words.addView(h.count);h.edit=ToolbarIcons.button(TagManagementActivity.this,"edit","重命名",()->{});h.edit.setImageDrawable(new ToolbarIcons.Icon("edit",getColor(R.color.text)));h.row.addView(h.edit);h.delete=ToolbarIcons.button(TagManagementActivity.this,"close","删除",()->{});h.delete.setImageDrawable(new ToolbarIcons.Icon("close",getColor(R.color.text)));h.row.addView(h.delete);h.row.setTag(h);}
            if(!groups&&h.color==null){h.color=ToolbarIcons.button(TagManagementActivity.this,"tag","标签颜色",()->{});h.row.addView(h.color,1);}
            Row row=getItem(n);h.name.setText(row.name);h.name.setTextColor(row.count>0?getColor(R.color.text):getColor(R.color.muted));h.name.setAlpha(row.count>0?1f:.55f);h.count.setText(groups?"组内标签："+row.count:"带标签："+row.count);h.count.setTextColor(getColor(R.color.accent));h.count.setAlpha(row.count>0?1f:.4f);h.edit.setContentDescription((groups?"编辑标签组：":"重命名：")+row.name);h.delete.setContentDescription("删除："+row.name);h.edit.setOnClickListener(v->edit(row));h.delete.setOnClickListener(v->remove(row));h.row.setOnClickListener(v->{if(groups)edit(row);});
            if(h.color!=null){h.color.setImageDrawable(new ToolbarIcons.Icon("tag",row.color==0?getColor(R.color.text):row.color));h.color.setContentDescription("标签颜色："+row.name);h.color.setOnClickListener(v->TagColors.edit(TagManagementActivity.this,row.id,value->reload()));}
            if(!groups)h.row.setOnClickListener(v->{
                LibraryQuery query=new LibraryQuery();query.mode="tag";query.id=row.id;
                startActivity(new Intent(TagManagementActivity.this,GalleryActivity.class).putExtra("query",query.json()).putExtra("title","# "+row.name));
            });
            return h.row;
        }
    };
    static final class Holder {LinearLayout row;TextView name,count;ImageButton edit,delete,color;}
    @Override protected void onDestroy(){generation++;super.onDestroy();}
}
