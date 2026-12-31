package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.InsetDrawable;
import android.widget.ScrollView;
import java.util.function.Consumer;

/** The result token and filters always come from the original management intent. */
final class SessionSort {
    private final LibraryQuery view;
    private final SortControls.Search controls;

    static void copyView(LibraryQuery from,LibraryQuery to){
        to.sort=from.sort;to.ascending=from.ascending;to.grouping=from.grouping;
        to.namePrefixChars=from.namePrefixChars;to.foldStacks=from.foldStacks;
    }

    SessionSort(Activity host,LibraryQuery source,Consumer<LibraryQuery> apply,Runnable custom){
        view=LibraryQuery.parse(source.json());
        ScrollView scroll=new ScrollView(host);
        var body=TagUi.column(host);
        int side=Ui.dp(host,16);
        body.setPadding(side,Ui.dp(host,4),side,Ui.dp(host,4));
        scroll.addView(body);
        var dialog=new GalleryDialogBuilder(host).setView(scroll).setNegativeButton("取消",null)
                .setPositiveButton("应用",(d,n)->apply.accept(view)).create();
        controls=new SortControls.Search(host,body,
                key->{view.sort=key;render();},
                asc->{view.ascending=asc;render();},
                unit->{view.grouping="bySort".equals(unit)?"day":unit;render();},
                chars->{view.namePrefixChars=chars;render();},
                custom==null?null:()->{dialog.dismiss();custom.run();});
        controls.hint(LibraryInsights.MODE.equals(source.mode)?"仅影响本次浏览":"仅影响本次管理");
        render();
        dialog.show();
        var window=dialog.getWindow();
        window.setTitle("管理排序");
        window.setBackgroundDrawable(new InsetDrawable(Ui.roundRect(GalleryTone.of(host).card,Ui.dp(host,12)),side));
    }

    private void render(){
        controls.render(view.sort,view.isAscending(),view.grouping,view.namePrefixChars);
    }
}
