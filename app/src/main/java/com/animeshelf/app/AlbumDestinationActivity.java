package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Shows the entire album hierarchy without loading any member media. */
public final class AlbumDestinationActivity extends BaseGalleryActivity {
    private record Destination(long id,String name,int depth,String hint,boolean enabled) {}

    private long source,selected=-1;
    private boolean merge,busy;
    private int generation;
    private String sourceName;
    private Button accept;
    private TextView heading;
    private List<Destination> destinations=List.of();

    static void open(Activity activity,long source,boolean merge){
        activity.startActivity(new Intent(activity,AlbumDestinationActivity.class)
                .putExtra("source",source).putExtra("merge",merge));
    }

    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        source=getIntent().getLongExtra("source",0);
        merge=getIntent().getBooleanExtra("merge",false);
        if(saved!=null)selected=saved.getLong("destination",-1);
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.addView(SettingsUi.toolbar(this,merge?"选择合并目标":"移动相册到"));
        heading=SettingsUi.note(this,"正在读取相册…");
        root.addView(heading);
        ListView list=new ListView(this);
        Ui.themeOverlay(list,GalleryTone.of(this).settings);
        list.setId(android.R.id.list);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,view,position,id)->{
            Destination row=destinations.get(position);
            if(busy||!row.enabled)return;
            selected=row.id;
            adapter.notifyDataSetChanged();
            updateButton();
        });
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        accept=Ui.button(this,merge?"合并到所选相册":"移动到所选位置");
        accept.setOnClickListener(v->confirm());
        root.addView(accept,new LinearLayout.LayoutParams(-1,Ui.dp(this,52)));
        updateButton();
        setContentView(root);
        SettingsUi.chrome(this,root);
    }

    @Override protected void onResume(){super.onResume();reload();}
    @Override protected void onFilesChanged(){if(!isFinishing()&&!busy)reload();}

    @Override protected void onSaveInstanceState(Bundle out){
        out.putLong("destination",selected);
        super.onSaveInstanceState(out);
    }

    private final BaseAdapter adapter=new BaseAdapter(){
        public int getCount(){return destinations.size();}
        public Destination getItem(int position){return destinations.get(position);}
        public long getItemId(int position){return getItem(position).id;}
        public boolean areAllItemsEnabled(){return false;}
        public boolean isEnabled(int position){return getItem(position).enabled;}
        public View getView(int position,View recycled,ViewGroup parent){
            Destination row=getItem(position);
            View view=TagUi.choiceRow(AlbumDestinationActivity.this,new TagUi.Choice(row.id,row.name,row.hint,row.depth),
                    selected==row.id,false,recycled);
            if(view!=recycled&&view.getTag() instanceof TagUi.ChoiceViews labels){
                int background=GalleryTone.of(AlbumDestinationActivity.this).settings;
                Ui.themeText(labels.name,background);
                Ui.themeText(labels.hint,background);
            }
            view.setEnabled(row.enabled);
            view.setAlpha(row.enabled?1f:.5f);
            return view;
        }
    };

    private void reload(){
        int token=++generation;
        TaskUi.worker.execute(()->{
            try{
                AppDatabase db=AppDatabase.get(this);
                Models.Album origin=AlbumOps.require(db,source);
                List<Destination> rows=new ArrayList<>();
                if(!merge)rows.add(new Destination(0,"顶层",0,origin.parentId==null?"当前所在位置":"",origin.parentId!=null));
                Set<Long> subtree=new HashSet<>();
                for(Models.Album album:Models.flattenAlbums(AlbumRules.definitions(db))){
                    boolean blocked=album.id==source||subtree.contains(album.parentId);
                    if(blocked)subtree.add(album.id);
                    boolean current=!merge&&Objects.equals(origin.parentId,album.id);
                    String type=album.smart?"智能相册":"普通相册";
                    String reason=album.id==source?"这是源相册":blocked?"属于源相册的下级":current?"当前所在位置":"";
                    rows.add(new Destination(album.id,album.name,album.depth,reason.isEmpty()?type:type+" · "+reason,
                            !blocked&&!current&&(!merge||!album.smart)));
                }
                runOnUiThread(()->{
                    if(token!=generation||isDestroyed()||isFinishing())return;
                    sourceName=origin.name;
                    destinations=rows;
                    if(selection()==null)selected=-1;
                    heading.setText((merge?"合并":"移动")+"「"+sourceName+"」");
                    adapter.notifyDataSetChanged();
                    updateButton();
                });
            }catch(Exception error){
                runOnUiThread(()->{
                    if(token==generation&&!isDestroyed()&&!isFinishing()){
                        destinations=List.of();
                        adapter.notifyDataSetChanged();
                        updateButton();
                        heading.setText(SidecarManager.message(error));
                    }
                });
            }
        });
    }

    private Destination selection(){
        for(Destination row:destinations)if(row.id==selected&&row.enabled)return row;
        return null;
    }

    private void updateButton(){accept.setEnabled(!busy&&selection()!=null);}

    private void confirm(){
        Destination target=selection();
        if(busy||target==null)return;
        if(merge){
            TagUi.confirm(this,"合并相册","将「"+sourceName+"」中的图片关系和子相册加入「"+target.name
                    +"」，更新相关智能规则并删除原相册。图片文件保留。",()->submit(target.id));
        }else submit(target.id);
    }

    private void submit(long target){
        if(busy)return;
        busy=true;
        updateButton();
        TaskUi.worker.execute(()->{
            try{
                AppDatabase db=AppDatabase.get(this);
                if(merge)AlbumOps.merge(db,source,target);
                else AlbumOps.move(db,source,target==0?null:target);
                TaskFeedback.toast(this,merge?"相册已合并":"相册已移动");
                runOnUiThread(()->AlbumUi.changed(this,this::finish));
            }catch(Exception error){
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    busy=false;
                    Ui.toast(this,(merge?"合并失败":"移动失败")+"："+SidecarManager.message(error));
                    updateButton();
                });
            }
        });
    }
}
