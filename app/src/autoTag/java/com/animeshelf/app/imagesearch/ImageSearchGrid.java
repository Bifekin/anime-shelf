package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.view.View;
import android.widget.GridView;
import com.animeshelf.app.MediaAdapter;
import com.animeshelf.app.Ui;

/** One real grid item per image so Android dispatches taps and accessibility actions directly. */
public final class ImageSearchGrid extends GridView {
    public final MediaAdapter images;

    public ImageSearchGrid(Context context) {
        super(context);
        setId(View.generateViewId());
        setNumColumns(Math.max(1,context.getSharedPreferences("display",0).getInt("columns",3)));
        setStretchMode(STRETCH_COLUMN_WIDTH);
        setHorizontalSpacing(Ui.dp(context,2));
        setVerticalSpacing(Ui.dp(context,2));
        images=new MediaAdapter(context,false);
        setAdapter(images);
    }

    public void refreshPresentation() {
        images.refreshDisplayPrefs();
        images.notifyDataSetChanged();
        invalidateViews();
    }

    long[] scrollAnchor() {
        int position=getFirstVisiblePosition();
        return getChildCount()==0||position>=images.getCount()?null
                :new long[]{images.getItemId(position),getChildAt(0).getTop()-getListPaddingTop()};
    }

    void restoreAnchor(long[] anchor) {
        if (images.getCount()==0) return;
        if (anchor!=null) {
            for (int i=0;i<images.getCount();i++) {
                if (images.getItemId(i)==anchor[0]) {
                    setSelectionFromTop(i,(int)anchor[1]);
                    return;
                }
            }
        }
        setSelection(0);
    }
}
