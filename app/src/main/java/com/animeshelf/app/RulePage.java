package com.animeshelf.app;
import android.app.*;
import android.content.DialogInterface;
import android.graphics.Color;
import android.view.*;
import android.widget.*;

/** A full-page staged editor. The toolbar owns the actual confirm/cancel actions. */
final class RulePage extends Dialog {
 final LinearLayout root,toolbar;final ImageButton confirm,close;
 RulePage(Activity a,String title,View body){super(a,android.R.style.Theme_Material_NoActionBar);root=TagUi.column(a);root.setFitsSystemWindows(true);root.setBackgroundColor(a.getColor(R.color.ink));toolbar=Ui.toolbar(a,title,null,null);toolbar.getChildAt(0).setOnClickListener(v->cancel());confirm=ToolbarIcons.button(a,"check","应用"+title,()->{});close=ToolbarIcons.button(a,"close","取消"+title,this::cancel);confirm.setImageDrawable(new ToolbarIcons.Icon("check",Color.WHITE));close.setImageDrawable(new ToolbarIcons.Icon("close",Color.WHITE));toolbar.addView(confirm);toolbar.addView(close);root.addView(toolbar);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);setCanceledOnTouchOutside(false);getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);Ui.blueChrome(a,getWindow(),root);}
 ImageButton getButton(int which){return which==DialogInterface.BUTTON_POSITIVE?confirm:which==DialogInterface.BUTTON_NEGATIVE?close:null;}
 @Override public void show(){super.show();getWindow().setLayout(-1,-1);}
}
