package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SelectionUi {
    static void count(TextView title,int selected,int total){title.setText(selected+"/"+total);title.setContentDescription("已选 "+selected+" 张，共 "+total+" 张；点击全选或清空选择");}
    static LinearLayout bar(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query,Runnable changed){
        LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.HORIZONTAL);row.setBackgroundColor(a.getColor(R.color.toolbar));int[] keys={R.id.btnTag,R.id.btnRating,R.id.btnFileTools,R.id.btnInfo,R.id.btnFav};String[] icons={"tag","star","rename","edit","more"},labels={"编辑标签","设置评分","重命名","编辑图片","更多操作"};
        for(int i=0;i<keys.length;i++){final int n=i;ViewerButton b=button(a,icons[i],labels[i]);b.setId(keys[i]);row.addView(b,new LinearLayout.LayoutParams(0,Ui.dp(a,48),1));b.setOnClickListener(v->{List<Long> chosen=ids.get();if(chosen.isEmpty())return;if(n==0)TagEditorActivity.open(a,chosen);else if(n==1)rating(a,chosen,changed);else if(n==2)a.startActivity(new Intent(a,FileTaskActivity.class).putExtra("selection",SelectionStore.save(a,chosen)).putExtra("action","rename"));else if(n==3){if(chosen.size()==1)a.startActivity(new Intent(a,EditorActivity.class).putExtra("id",chosen.get(0)));else Ui.toast(a,"请选择一张图片编辑");}else menu(a,b,chosen,query.get(),changed);});}return row;
    }
    static ViewerButton button(Activity a,String icon,String label){ViewerButton b=new ViewerButton(a);b.glyph(icon,false);b.setContentDescription(label);b.setTooltipText(label);return b;}
    static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query){
        LinearLayout row=new LinearLayout(a);row.setOrientation(LinearLayout.HORIZONTAL);String[] icons={"share","trash","play"},labels={"分享所选图片","删除所选图片","播放所选图片"};for(int i=0;i<3;i++){final int n=i;ViewerButton b=button(a,icons[i],labels[i]);b.setId(new int[]{R.id.btnShare,R.id.btnDelete,R.id.btnSlideshow}[i]);row.addView(b,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));b.setOnClickListener(v->{List<Long> chosen=ids.get();if(chosen.isEmpty())return;if(n==0)share(a,chosen);else if(n==1)TrashUi.confirm(a,chosen);else a.startActivity(new Intent(a,ViewerActivity.class).putExtra("selection",SelectionStore.save(a,chosen)).putExtra("query",query.get().json()).putExtra("slideshow",true));});}row.setVisibility(View.GONE);return row;
    }
    static void enabled(LinearLayout row,boolean enabled){for(int i=0;i<row.getChildCount();i++)row.getChildAt(i).setEnabled(enabled);}
    static void rating(Activity a,List<Long> ids,Runnable done){new AlertDialog.Builder(a).setTitle("评分").setItems(new String[]{"未评分","1 星","2 星","3 星","4 星","5 星"},(d,n)->BatchMenu.edit(a,ids,"设置评分",id->AppDatabase.get(a).setRating(id,n),done)).setNegativeButton("取消",null).show();}
    static void share(Activity a,List<Long> ids){if(ids.isEmpty())return;if(ids.size()>200){Ui.toast(a,"单次分享最多 200 张，请减少选择");return;}ArrayList<android.net.Uri> uris=new ArrayList<>();for(long id:ids){Models.MediaItem m=AppDatabase.get(a).getMedia(id);if(m!=null)uris.add(ShareProvider.shareUri(m));}if(uris.isEmpty())return;Intent it=new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);ClipData clip=ClipData.newRawUri("图片",uris.get(0));for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));it.setClipData(clip);try{a.startActivity(Intent.createChooser(it,"分享图片"));}catch(Exception e){Ui.toast(a,"没有可接收的应用");}}
    static void menu(Activity a,View anchor,List<Long> ids,LibraryQuery query,Runnable done){SelectionActions.show(a,anchor,ids,query,done);}
}
