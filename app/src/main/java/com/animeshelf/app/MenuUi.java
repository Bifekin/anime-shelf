package com.animeshelf.app;

import android.app.*;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

/** Shared secondary-menu presentation. Entries retain their original action indices. */
final class MenuUi {
    static final class Entry {
        final String label,icon,hint,group;final boolean danger;
        Entry(String label,String icon,String hint,String group,boolean danger){this.label=label;this.icon=icon;this.hint=hint;this.group=group;this.danger=danger;}
    }
    static Entry entry(String label,String icon,String hint,String group){return new Entry(label,icon,hint,group,false);}
    static Entry danger(String label,String icon,String hint,String group){return new Entry(label,icon,hint,group,true);}
    static GradientDrawable rounded(Context c,int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(Ui.dp(c,radius));return d;}
    static LinearLayout row(Context c,Entry e){
        LinearLayout row=new LinearLayout(c);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(c,12),Ui.dp(c,12),Ui.dp(c,12),Ui.dp(c,12));row.setMinimumHeight(Ui.dp(c,60));
        int tint=c.getColor(e.danger?R.color.menu_danger:R.color.accent);row.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf((tint&0x00ffffff)|0x22000000),rounded(c,c.getColor(R.color.surface),12),null));
        ImageView icon=new ImageView(c);icon.setImageDrawable(new Glyph(e.icon,tint));icon.setPadding(Ui.dp(c,9),Ui.dp(c,9),Ui.dp(c,9),Ui.dp(c,9));icon.setBackground(rounded(c,(tint&0x00ffffff)|0x14000000,12));icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(icon,new LinearLayout.LayoutParams(Ui.dp(c,38),Ui.dp(c,38)));
        LinearLayout text=new LinearLayout(c);text.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMarginStart(Ui.dp(c,14));row.addView(text,lp);
        TextView label=Ui.title(c,e.label,15);label.setTypeface(label.getTypeface(),Typeface.NORMAL);if(e.danger)label.setTextColor(tint);text.addView(label);
        if(e.hint!=null&&!e.hint.isEmpty()){TextView hint=Ui.muted(c,e.hint);hint.setTextSize(12);hint.setPadding(0,Ui.dp(c,4),0,0);text.addView(hint);}
        TextView arrow=Ui.muted(c,"›");arrow.setTextSize(22);arrow.setPadding(Ui.dp(c,10),0,0,0);arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(arrow);
        row.setContentDescription(e.label+(e.hint==null||e.hint.isEmpty()?"":"，"+e.hint));return row;
    }
    static AlertDialog show(Activity a,String title,String subtitle,Entry[] entries,java.util.function.IntConsumer action){
        LinearLayout heading=new LinearLayout(a);heading.setOrientation(LinearLayout.VERTICAL);heading.setPadding(Ui.dp(a,24),Ui.dp(a,24),Ui.dp(a,24),Ui.dp(a,12));heading.addView(Ui.title(a,title,21));
        if(subtitle!=null&&!subtitle.isEmpty()){TextView text=Ui.muted(a,subtitle);text.setPadding(0,Ui.dp(a,6),0,0);heading.addView(text);}
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return entries.length;}public Entry getItem(int n){return entries[n];}public long getItemId(int n){return n;}
            public View getView(int position,View recycled,ViewGroup parent){
                Entry e=entries[position];LinearLayout outer=new LinearLayout(a);outer.setOrientation(LinearLayout.VERTICAL);outer.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),Ui.dp(a,4));
                if(e.group!=null&&!e.group.isEmpty()&&(position==0||!e.group.equals(entries[position-1].group))){TextView group=Ui.muted(a,e.group);group.setTextSize(11);group.setTextColor(a.getColor(R.color.accent));group.setPadding(Ui.dp(a,12),Ui.dp(a,12),0,Ui.dp(a,8));outer.addView(group);}
                outer.addView(row(a,e));return outer;
            }
        };
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(title).setCustomTitle(heading).setAdapter(adapter,(d,n)->action.accept(n)).setNegativeButton("关闭",null).create();dialog.show();
        ListView list=dialog.getListView();list.setDivider(null);list.setSelector(android.R.color.transparent);polish(dialog);return dialog;
    }
    static AlertDialog polish(AlertDialog dialog){Window w=dialog.getWindow();if(w!=null){Context c=dialog.getContext();w.setBackgroundDrawable(rounded(c,c.getColor(R.color.surface),20));w.setLayout(Math.min(c.getResources().getDisplayMetrics().widthPixels-Ui.dp(c,32),Ui.dp(c,480)),ViewGroup.LayoutParams.WRAP_CONTENT);}return dialog;}
    static final class Glyph extends Drawable {
        final String kind;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(String kind,int color){this.kind=kind;p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);}
        public void draw(Canvas canvas){int save=canvas.save();Rect b=getBounds();canvas.translate(b.left,b.top);canvas.scale(b.width()/24f,b.height()/24f);
            switch(kind){
                case "tag":path(canvas,3,4,12,4,21,13,13,21,3,11,3,4);canvas.drawCircle(7,8,1,p);break;
                case "star":path(canvas,12,3,15,9,22,10,17,15,18,22,12,18,6,22,7,15,2,10,9,9,12,3);break;
                case "copy":canvas.drawRoundRect(8,7,21,21,2,2,p);path(canvas,16,4,16,2,3,2,3,16,5,16);break;
                case "folder":path(canvas,2,7,2,20,22,20,22,6,12,6,10,3,2,3,2,7);break;
                case "album":canvas.drawRoundRect(4,3,21,21,1,1,p);canvas.drawCircle(9,8,1.5f,p);path(canvas,6,18,12,12,17,17,19,15);break;
                case "smart":canvas.drawCircle(12,8,6,p);path(canvas,8,13,8,18,16,18,16,13);path(canvas,9,21,15,21);break;
                case "trash":path(canvas,4,6,20,6);path(canvas,7,6,8,21,16,21,17,6);path(canvas,9,3,15,3);path(canvas,10,10,10,17);path(canvas,14,10,14,17);break;
                case "share":canvas.drawCircle(5,12,3,p);canvas.drawCircle(19,5,3,p);canvas.drawCircle(19,19,3,p);path(canvas,8,10,16,6);path(canvas,8,14,16,18);break;
                case "grid":for(int x:new int[]{3,14})for(int y:new int[]{3,14})canvas.drawRoundRect(x,y,x+7,y+7,1,1,p);break;
                case "sort":path(canvas,3,6,21,6);path(canvas,3,12,16,12);path(canvas,3,18,11,18);break;
                case "restore":canvas.drawArc(4,4,21,21,205,290,false,p);path(canvas,3,3,3,10,10,10);path(canvas,13,8,13,13,16,15);break;
                case "edit":path(canvas,4,16,16,4,20,8,8,20,3,21,4,16);path(canvas,13,7,17,11);break;
                case "file":path(canvas,5,2,15,2,21,8,21,22,5,22,5,2);path(canvas,15,2,15,8,21,8);path(canvas,9,13,17,13);path(canvas,9,17,15,17);break;
                default:canvas.drawCircle(12,12,9,p);path(canvas,8,12,11,15,17,9);
            }canvas.restoreToCount(save);
        }
        void path(Canvas c,float... xy){Path path=new Path();path.moveTo(xy[0],xy[1]);for(int n=2;n<xy.length;n+=2)path.lineTo(xy[n],xy[n+1]);c.drawPath(path,p);}
        public void setAlpha(int alpha){p.setAlpha(alpha);}public void setColorFilter(ColorFilter filter){p.setColorFilter(filter);}public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
