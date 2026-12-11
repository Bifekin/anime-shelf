package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SelectionUi {
    static void applyCloseButton(View button,String contentDescription,Runnable onCancel){
        if(button instanceof ImageView iv){
            Drawable icon=iv.getContext().getDrawable(R.drawable.ic_nav_close);
            if(icon!=null){
                icon=icon.mutate();
                icon.setTint(Color.WHITE);
            }
            iv.setImageDrawable(icon);
            iv.setScaleType(ImageView.ScaleType.CENTER);
        }else if(button instanceof TextView tv){
            Ui.setVectorIcon(tv,R.drawable.ic_nav_close);
        }
        button.setContentDescription(contentDescription);
        button.setTooltipText(contentDescription);
        if(onCancel!=null)button.setOnClickListener(v->onCancel.run());
    }

    static ImageButton closeButton(Activity a,String contentDescription,Runnable onCancel){
        ImageButton b=ToolbarIcons.button(a,"close",contentDescription,onCancel);
        applyCloseButton(b,contentDescription,onCancel);
        return b;
    }

    static void bindCountButton(TextView view,int selected,int total,String unit,Runnable onToggleAll){
        view.setText(selected+" / "+total+" ▾");
        view.setTextColor(Color.WHITE);
        view.setTextSize(18);
        view.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        view.setMinHeight(Ui.dp(view.getContext(),48));
        view.setContentDescription("已选 "+selected+" "+unit+"，共 "+total+" "+unit+"；点击全选或取消全选");
        view.setOnClickListener(onToggleAll==null?null:v->onToggleAll.run());
        view.setClickable(onToggleAll!=null);
    }

    static void count(TextView title, StackSelection selection, int total) {
        if (selection.stacks() == 0) { count(title,selection.size(),total); return; }
        String label="已选 "+selection.size()+" 项（含 "+selection.stacks()+" 个堆叠，共 "+selection.expandedSize()+" 张）";
        title.setText(label+" ▾");
        title.setContentDescription(label+"；点击全选或取消全选");
    }

    public static void count(TextView title,int selected,int total){
        title.setText(selected+" / "+total+" ▾");
        title.setContentDescription("已选 "+selected+" 张，共 "+total+" 张；点击全选或取消全选");
    }
    public static LinearLayout bar(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query,Runnable changed){
        LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        GradientDrawable capsule=new GradientDrawable();
        capsule.setColor(a.getColor(R.color.toolbar));
        capsule.setCornerRadius(Ui.dp(a,26));
        capsule.setStroke(Ui.dp(a,1),0x33ffffff);
        row.setBackground(capsule);
        row.setElevation(Ui.dp(a,8));
        row.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        row.setClipToOutline(true);
        row.setTag(ids);
        int[] keys={R.id.btnFileTools,R.id.btnViewerSave,R.id.btnTag,R.id.btnRating,R.id.btnFav,R.id.btnMoreViewer};
        String[] icons={"rename","metadataUpdate","tag","ratingAction","favoriteAction","more"},labels={"重命名","保存元数据","编辑标签","设置评分","收藏所选图片","更多操作"};
        for(int i=0;i<keys.length;i++){final int n=i;ViewerButton button=button(a,icons[i],labels[i]);button.setId(keys[i]);row.addView(button,new LinearLayout.LayoutParams(Ui.dp(a,Math.min(52,a.getResources().getConfiguration().screenWidthDp/keys.length)),Ui.dp(a,52)));
            button.setOnClickListener(v->{List<Long> chosen=ids.get();if(chosen.isEmpty())return;
                if(n<5&&"smart".equals(query.get().mode)&&TrashUi.archivedCount(AppDatabase.get(a),chosen)>0){Ui.toast(a,"请先从回收站恢复所选媒体");return;}
                switch(n){case 0:FileActionUi.perform(a,chosen,"rename",query.get());break;case 1:SelectionActions.metadata(a,chosen,query.get(),false,changed);break;case 2:TagEditorActivity.open(a,chosen,0,false,query.get());break;
                    case 3:rating(a,button,chosen,query.get(),changed);break;
                    case 4:stackMetadata(a,"设置收藏",chosen,query.get(),finalIds->favorite(a,finalIds,()->{
                        enabled(row,!ids.get().isEmpty());changed.run();
                    }));break;default:menu(a,button,chosen,query.get(),changed);}
            });
        }return row;
    }
    static boolean allFavorite(AppDatabase db,List<Long> ids){
        if(ids.isEmpty())return false;
        for(int start=0;start<ids.size();start+=BulkMetadataEdit.PAGE){List<Long> page=ids.subList(start,Math.min(start+BulkMetadataEdit.PAGE,ids.size()));
            try(android.database.Cursor rows=db.getReadableDatabase().rawQuery("SELECT COUNT(*),COALESCE(MIN(favorite),0) FROM media WHERE id IN("+BulkMetadataEdit.marks(page.size())+")",page.stream().map(String::valueOf).toArray(String[]::new))){rows.moveToFirst();if(rows.getInt(0)!=page.size()||rows.getInt(1)!=1)return false;}
        }return true;
    }
    static void favorite(Activity a,List<Long> ids,Runnable changed){
        List<Long> chosen=new ArrayList<>(new LinkedHashSet<>(ids));
        TaskUi.notice(a,"设置收藏",progress->{
            AppDatabase db=AppDatabase.get(a);
            boolean remove=allFavorite(db,chosen);
            int count=BulkMetadataEdit.value(db,chosen,null,!remove,progress);
            MetadataQueue.changed(a);
            return (remove?"已取消收藏 ":"已收藏 ")+count+" 张；元数据尚未写入磁盘。";
        },changed);
    }
    static ViewerButton button(Activity a,String icon,String label){ViewerButton b=new ViewerButton(a);b.glyph(icon,false);b.setContentDescription(label);b.setTooltipText(label);return b;}
    public static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query){return top(a,ids,query,false);}
    public static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query,boolean trash){
        LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.HORIZONTAL);if(trash){ViewerButton restore=button(a,"restore","恢复所选图片"),purge=button(a,"trash","永久删除所选图片");row.addView(restore,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));row.addView(purge,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));restore.setOnClickListener(v->TrashUi.restore(a,ids.get()));purge.setOnClickListener(v->TrashUi.purge(a,ids.get()));row.setVisibility(View.GONE);return row;}String[] icons={"share","trash","play"},labels={"分享所选图片","删除所选图片","播放所选图片"};for(int i=0;i<3;i++){final int n=i;ViewerButton b=button(a,icons[i],labels[i]);b.setId(new int[]{R.id.btnShare,R.id.btnDelete,R.id.btnSlideshow}[i]);row.addView(b,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));b.setOnClickListener(v->{List<Long> chosen=ids.get();if(chosen.isEmpty())return;if(n==0)shareMenu(a,b,chosen,query.get());else if(n==1)TrashUi.confirm(a,chosen,query.get());else a.startActivity(new Intent(a,ViewerActivity.class).putExtra("selection",SelectionStore.save(a,chosen)).putExtra("query",query.get().json()).putExtra("slideshow",true));});}row.setVisibility(View.GONE);return row;
    }
    public static void enabled(LinearLayout row,boolean enabled){
        if(row.getTag() instanceof java.util.function.Supplier){
            @SuppressWarnings("unchecked") java.util.function.Supplier<List<Long>> source=(java.util.function.Supplier<List<Long>>)row.getTag();List<Long> chosen=new ArrayList<>(source.get());
            Models.MediaItem single=chosen.size()==1?AppDatabase.get(row.getContext()).getMedia(chosen.get(0)):null;
            View rating=row.findViewById(R.id.btnRating);if(rating instanceof ViewerButton)((ViewerButton)rating).glyph("ratingAction",single!=null&&single.rating>0);
            ViewerButton favorite=row.findViewById(R.id.btnFav);if(favorite!=null){
                Object token=new Object();favorite.setTag(token);favorite.glyph("favoriteAction",single!=null&&single.favorite);favorite.setContentDescription(single!=null&&single.favorite?"取消收藏所选图片":"收藏所选图片");
                if(chosen.size()>1)TaskUi.worker.execute(()->{boolean all=allFavorite(AppDatabase.get(row.getContext()),chosen);favorite.post(()->{if(favorite.getTag()==token){favorite.glyph("favoriteAction",all);favorite.setContentDescription(all?"取消收藏所选图片":"收藏所选图片");}});});
            }
        }
        buttonsEnabled(row,enabled);
    }
    static void buttonsEnabled(LinearLayout row,boolean enabled){
        for(int i=0;i<row.getChildCount();i++)row.getChildAt(i).setEnabled(enabled);
    }
    static void stackMetadata(Activity a,String title,List<Long> ids,LibraryQuery query,java.util.function.Consumer<List<Long>> save){
        if(StackUi.targets(ids)==null){save.accept(ids);return;}
        var prefs=a.getSharedPreferences("display",0);
        android.widget.CheckBox scope=StackUi.range(a,ids,prefs.getBoolean("syncStackMetadata",false));
        scope.setText("同步到堆叠内全部可见版本（+"+(StackUi.targets(ids).expandedSize-ids.size())+" 张）");
        new AlertDialog.Builder(a).setTitle(title).setView(scope).setNegativeButton("取消",null)
                .setPositiveButton("应用",(d,n)->{
                    prefs.edit().putBoolean("syncStackMetadata",scope.isChecked()).apply();
                    StackUi.resolve(a,ids,query,scope.isChecked(),save);
                }).show();
    }
    static PopupMenu rating(Activity a,View anchor,List<Long> ids,Runnable done){return rating(a,anchor,ids,new LibraryQuery(),done);}
    static PopupMenu rating(Activity a,View anchor,List<Long> ids,LibraryQuery query,Runnable done){
        if(StackUi.targets(ids)!=null){
            var prefs=a.getSharedPreferences("display",0);
            android.widget.CheckBox scope=StackUi.range(a,ids,prefs.getBoolean("syncStackMetadata",false));
            LinearLayout body=StackUi.column(a);
            body.addView(scope);
            AlertDialog choice=new AlertDialog.Builder(a).setTitle("设置评分").setView(body).setNegativeButton("取消",null).create();
            for(int i=0;i<=5;i++){
                int value=i;
                body.addView(StackUi.action(a,value==0?"清除评级":"★ "+value,()->{
                    choice.dismiss();
                    prefs.edit().putBoolean("syncStackMetadata",scope.isChecked()).apply();
                    StackUi.resolve(a,ids,query,scope.isChecked(),chosen->BatchMenu.value(a,chosen,value,null,done));
                }));
            }
            choice.show();
            return null;
        }
        PopupMenu menu=new PopupMenu(a,anchor);String[] labels={"清除评级","1","2","3","4","5"};for(int n=0;n<labels.length;n++)menu.getMenu().add(0,n,n,labels[n]);menu.setOnMenuItemClickListener(item->{stackMetadata(a,"设置评分",ids,query,chosen->BatchMenu.value(a,chosen,item.getItemId(),null,done));return true;});menu.show();return menu;}
    private static void shareMenu(Activity a, View anchor, List<Long> ids, LibraryQuery query) {
        StackSelection.Targets targets=StackUi.targets(ids);
        if(targets==null){share(a,ids);return;}
        PopupMenu menu=new PopupMenu(a,anchor);
        menu.getMenu().add("分享所选代表图（"+ids.size()+" 张）").setOnMenuItemClickListener(item->{share(a,ids);return true;});
        menu.getMenu().add("分享整组可见版本（"+targets.expandedSize+" 张）").setOnMenuItemClickListener(item->{
            StackUi.resolve(a,ids,query,true,expanded->share(a,expanded));return true;});
        menu.show();
    }
    static void share(Activity a,List<Long> ids){if(ids.isEmpty())return;if(ids.size()>200){Ui.toast(a,"单次分享最多 200 张，请减少选择");return;}ArrayList<android.net.Uri> uris=new ArrayList<>();for(long id:ids){Models.MediaItem m=AppDatabase.get(a).getMedia(id);if(m!=null){if(m.hidden||com.animeshelf.app.hidden.HiddenStore.protects(AppDatabase.get(a).getReadableDatabase(),id)){Ui.toast(a,"所选图片包含隐藏图片，请先取消隐藏");return;}uris.add(ShareProvider.shareUri(a,m));}}if(uris.isEmpty())return;Intent it=new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);ClipData clip=ClipData.newRawUri("图片",uris.get(0));for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));it.setClipData(clip);try{a.startActivity(Intent.createChooser(it,"分享图片"));}catch(Exception e){Ui.toast(a,"没有可接收的应用");}}
    public static PopupMenu menu(Activity a,View anchor,List<Long> ids,LibraryQuery query,Runnable done){return SelectionActions.show(a,anchor,ids,query,done);}
}
