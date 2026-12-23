package com.animeshelf.app;
import android.app.Activity;
import android.graphics.Color;
import android.widget.*;
import java.util.*;
final class FolderBreadcrumb extends HorizontalScrollView {
 final Activity owner;final LinearLayout bar;final ArrayList<String> trail=new ArrayList<>();final java.util.function.Consumer<String> jump;
 FolderBreadcrumb(Activity a,java.util.function.Consumer<String> click){
     super(a);
     owner=a;
     jump=click;
     Ui.themePanel(this,GalleryPalette.toolbar(a));
     bar=new LinearLayout(a);
     addView(bar);
 }
 static List<String> chain(String key){int split=key.indexOf('|');if(split<0)return Collections.emptyList();String volume=key.substring(0,split),path=key.substring(split+1).trim().isEmpty()?"":FolderUtils.normalize(key.substring(split+1));List<String> list=new ArrayList<>();list.add(volume+"|");String current="";for(String name:path.split("/")){if(name.isEmpty())continue;current+=current.isEmpty()?name:"/"+name;list.add(volume+"|"+current);}return list;}
 void show(String current){
     if(!trail.contains(current)){trail.clear();trail.addAll(chain(current));}
     bar.removeAllViews();
     int surface=GalleryPalette.toolbar(owner);
     for(String key:trail){
         String path=key.substring(key.indexOf('|')+1);
         String name=path.isEmpty()?(key.startsWith("primary|")?"内部存储":key.substring(0,key.indexOf('|'))):path.substring(path.lastIndexOf('/')+1);
         TextView chip=new TextView(owner);
         chip.setText((bar.getChildCount()==0?"":" › ")+name);
         chip.setTextColor(key.equals(current)?Color.WHITE:0xffa2acd3);
         chip.setTextSize(14);
         chip.setPadding(Ui.dp(owner,8),Ui.dp(owner,12),Ui.dp(owner,8),Ui.dp(owner,12));
         chip.setContentDescription((key.equals(current)?"当前目录：":"跳转到：")+name);
         chip.setOnClickListener(v->jump.accept(key));
         Ui.themeText(chip,surface);
         bar.addView(chip);
     }
 }
}
