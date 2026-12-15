package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;

/** Style the system button bar once after inflation. Callers retain their own show/click listeners. */
public final class GalleryDialogBuilder extends AlertDialog.Builder {
    private final boolean destructive;

    public GalleryDialogBuilder(Context context){
        this(context,false);
    }

    public GalleryDialogBuilder(Context context,boolean destructive){
        super(context);
        this.destructive=destructive;
    }

    @Override public AlertDialog show(){
        AlertDialog dialog=super.create();
        dialog.show();
        ActionStyle.dialog(dialog,destructive);
        return dialog;
    }

    @Override public AlertDialog create(){
        AlertDialog dialog=super.create();
        dialog.getWindow().getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View view){
                view.removeOnAttachStateChangeListener(this);
                ActionStyle.dialog(dialog,destructive);
            }
            @Override public void onViewDetachedFromWindow(View view){}
        });
        return dialog;
    }
}
