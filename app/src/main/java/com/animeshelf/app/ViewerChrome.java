package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Compact viewer panels: bounded thumbnails and independently persisted information rows. */
final class ViewerChrome {
    final ViewerActivity owner;final SharedPreferences prefs;final List<ViewerButton> stars=new ArrayList<>();final ViewerButton quickFavorite;
    final String[] keys={"filename","path","resolution","size","megapixels","tags","quickRating","filmstrip","arrows"};
    final String[] labels={"文件名","显示完整路径","分辨率","文件大小","百万像素","标签","快捷评分与收藏","缩略图条","左右翻页按钮"};
    final boolean[] defaults={true,true,true,true,true,true,true,false,false};
    Models.MediaItem media;long[] ids;int index,stripStart=-1,stripEnd=-1;long[] shownIds;
    ViewerChrome(ViewerActivity a){owner=a;prefs=a.getSharedPreferences("viewer",0);int[] buttons={R.id.btnBack,R.id.btnViewerPanel,R.id.btnMoreViewer,R.id.btnDelete,R.id.btnInfo,R.id.btnViewerSave,R.id.btnTag,R.id.btnRating,R.id.btnFav,R.id.btnPrev,R.id.btnNext};String[] icons={"back","panel","more","trash","info","save","tag","ratingAction","favoriteAction","previous","next"};for(int n=0;n<buttons.length;n++)((ViewerButton)a.findViewById(buttons[n])).glyph(icons[n],false);
        LinearLayout quick=a.findViewById(R.id.viewerQuickRating);for(int n=1;n<=5;n++){final int value=n;ViewerButton b=new ViewerButton(a);b.setContentDescription("评分 "+n+" 星，长按清除评分");b.setTooltipText(n+" 星");b.glyph("quickStar",false);b.setOnClickListener(v->{if(media!=null)a.quickRating(media.rating==value?0:value);});b.setOnLongClickListener(v->{a.quickRating(0);return true;});quick.addView(b,new LinearLayout.LayoutParams(Ui.dp(a,36),Ui.dp(a,48)));stars.add(b);}quickFavorite=new ViewerButton(a);quickFavorite.glyph("quickHeart",false);quickFavorite.setContentDescription("收藏");quickFavorite.setOnClickListener(v->a.findViewById(R.id.btnFav).performClick());LinearLayout.LayoutParams heart=new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48));heart.leftMargin=Ui.dp(a,12);quick.addView(quickFavorite,heart);
        a.findViewById(R.id.btnViewerPanel).setOnClickListener(v->settings());a.findViewById(R.id.viewerTags).setOnClickListener(v->a.findViewById(R.id.btnTag).performClick());int width=a.getResources().getConfiguration().screenWidthDp;
        LinearLayout actions=a.findViewById(R.id.viewerActions);actions.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1,Ui.dp(a,52),Gravity.END));
        actions.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        for(int n=0;n<actions.getChildCount();n++)actions.getChildAt(n).setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a,Math.min(52,width/actions.getChildCount())),Ui.dp(a,48)));


    }
    boolean on(int n){return prefs.getBoolean(keys[n],defaults[n]);}
    void settings(){if(owner.readOnly())return;boolean[] draft=new boolean[keys.length];for(int n=0;n<draft.length;n++)draft[n]=on(n);new AlertDialog.Builder(owner).setTitle("大图面板显示").setMultiChoiceItems(labels,draft,(d,n,checked)->draft[n]=checked).setPositiveButton("应用",(d,n)->{SharedPreferences.Editor e=prefs.edit();for(int k=0;k<keys.length;k++)e.putBoolean(keys[k],draft[k]);e.apply();if(media!=null){update(media,ids,index);owner.refreshChrome();}}).setNeutralButton("恢复默认",(d,n)->{SharedPreferences.Editor e=prefs.edit();for(String key:keys)e.remove(key);e.apply();if(media!=null){update(media,ids,index);owner.refreshChrome();}}).setNegativeButton("取消",null).show();}
    void visibility(int id,boolean show){owner.findViewById(id).setVisibility(show?View.VISIBLE:View.GONE);}
    void update(Models.MediaItem m,long[] all,int at){media=m;ids=all;index=at;
        TextView filename=owner.findViewById(R.id.viewerFilename),specs=owner.findViewById(R.id.viewerSpecs),tags=owner.findViewById(R.id.viewerTags);filename.setText(on(1)&&m.path!=null&&!m.path.isEmpty()?m.path:m.name);visibility(R.id.viewerFilename,on(0));
        List<String> details=new ArrayList<>();if(on(2))details.add(m.width+" × "+m.height);if(on(3))details.add(Ui.size(m.size));if(on(4)&&m.width>0&&m.height>0)details.add(String.format(Locale.ROOT,"%.1f MP",(double)m.width*m.height/1000000));specs.setText(String.join(", ",details));visibility(R.id.viewerSpecs,!details.isEmpty());
        List<String> names=owner.viewerTags(m.id);tags.setText(String.join(", ",names));visibility(R.id.viewerTagScroll,on(5)&&!names.isEmpty());visibility(R.id.viewerQuickRating,on(6)&&!owner.readOnly());for(int n=0;n<stars.size();n++)stars.get(n).glyph("quickStar",n<m.rating);quickFavorite.glyph("quickHeart",m.favorite);quickFavorite.setContentDescription(m.favorite?"取消收藏":"收藏");((ViewerButton)owner.findViewById(R.id.btnFav)).glyph("favoriteAction",m.favorite);((ViewerButton)owner.findViewById(R.id.btnRating)).glyph("ratingAction",m.rating>0);owner.findViewById(R.id.btnRating).setContentDescription("评分："+m.rating+" 星");owner.findViewById(R.id.btnFav).setContentDescription(m.favorite?"取消收藏":"收藏");visibility(R.id.btnPrev,on(8));visibility(R.id.btnNext,on(8));owner.findViewById(R.id.btnPrev).setEnabled(at>0);owner.findViewById(R.id.btnNext).setEnabled(at+1<all.length);visibility(R.id.viewerFilmstrip,on(7)&&!owner.readOnly());if(on(7))strip();
    }
    void strip(){LinearLayout row=owner.findViewById(R.id.viewerThumbnails);int start=Math.max(0,index-7),end=Math.min(ids.length,start+15);if(index<stripStart||index>=stripEnd||shownIds!=ids){row.removeAllViews();stripStart=start;stripEnd=end;shownIds=ids;for(int n=start;n<end;n++){final int target=n;Models.MediaItem item=owner.viewerItem(ids[n]);if(item==null)continue;ImageView thumb=new ImageView(owner);thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);thumb.setTag(R.id.viewerThumbnails,n);thumb.setContentDescription("转到第 "+(n+1)+" 张："+item.name);GradientDrawable bg=new GradientDrawable();bg.setColor(Color.BLACK);bg.setStroke(Ui.dp(owner,n==index?2:0),0xffaabaff);thumb.setBackground(bg);thumb.setPadding(Ui.dp(owner,2),Ui.dp(owner,2),Ui.dp(owner,2),Ui.dp(owner,2));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(Ui.dp(owner,68),-1);lp.setMargins(2,4,2,4);row.addView(thumb,lp);ThumbnailLoader.get(owner).load(item,thumb,160);thumb.setOnClickListener(v->owner.jumpTo(target));}}for(int n=0;n<row.getChildCount();n++){ImageView image=(ImageView)row.getChildAt(n);int target=(Integer)image.getTag(R.id.viewerThumbnails);GradientDrawable border=new GradientDrawable();border.setColor(Color.BLACK);border.setStroke(Ui.dp(owner,target==index?2:0),0xffaabaff);image.setBackground(border);if(target==index)ThumbnailLoader.get(owner).load(media,image,160);}HorizontalScrollView scroll=owner.findViewById(R.id.viewerFilmstrip);scroll.post(()->scroll.scrollTo(Ui.dp(owner,70)*Math.max(0,index-stripStart)-scroll.getWidth()/2+Ui.dp(owner,34),0));}
    void controls(boolean visible){boolean present=owner.hasCurrentMedia(),info=owner.informationVisible&&present,bars=visible&&present;
        boolean browse=!owner.readOnly();
        visibility(R.id.btnViewerPanel,browse);visibility(R.id.btnMoreViewer,browse);visibility(R.id.viewerInformation,info);SlideChrome.vertical(owner.findViewById(R.id.viewerActionBar),bars&&!owner.readOnly(),1);visibility(R.id.viewerQuickRating,browse&&on(6));visibility(R.id.viewerFilmstrip,bars&&on(7)&&browse);
        SlideChrome.vertical(owner.findViewById(R.id.viewerToolbar),visible,-1);
        SlideChrome.vertical(owner.findViewById(R.id.viewerBottom),present&&(info||bars&&!owner.readOnly()),1);visibility(R.id.btnPrev,bars&&on(8)&&browse);visibility(R.id.btnNext,bars&&on(8)&&browse);
    }
}
