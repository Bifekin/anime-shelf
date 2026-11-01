package com.animeshelf.app;
import android.app.Activity;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import java.util.List;

/** Recycled directory rows in the same scrolling adapter as sibling media. */
final class FolderPrefix implements MediaGridView.Prefix {
    final Activity activity;final MediaGridView grid;final List<Models.FolderNode> folders;final boolean nested;final Runnable changed;final FolderSelection selection;
    FolderPrefix(Activity a,MediaGridView grid,List<Models.FolderNode> folders,boolean nested,Runnable changed){activity=a;this.grid=grid;this.folders=folders;this.nested=nested;this.changed=changed;selection=((GalleryActivity)a).folderSelection(folders);}
    public int count(){return 1+(folders.size()+grid.mediaColumns()-1)/grid.mediaColumns();}
    public View view(int position,View recycled,ViewGroup parent){
        if(position==0){TextView heading=recycled instanceof TextView?(TextView)recycled:new TextView(activity);heading.setText("文件夹 · "+folders.size());heading.setTextSize(16);heading.setTextColor(android.graphics.Color.WHITE);heading.setBackgroundColor(activity.getColor(R.color.toolbar));heading.setGravity(Gravity.CENTER_VERTICAL);heading.setPadding(Ui.dp(activity,10),0,Ui.dp(activity,10),0);heading.setLayoutParams(new AbsListView.LayoutParams(-1,Ui.dp(activity,36)));return heading;}
        LinearLayout row=recycled instanceof LinearLayout?(LinearLayout)recycled:new LinearLayout(activity);int columns=grid.mediaColumns(),gap=Ui.dp(activity,2),width=grid.getWidth()>0?grid.getWidth():activity.getResources().getDisplayMetrics().widthPixels,side=Math.max(Ui.dp(activity,40),(width-grid.getPaddingLeft()-grid.getPaddingRight()-gap*(columns-1))/columns);row.setLayoutParams(new AbsListView.LayoutParams(-1,side));
        if(row.getChildCount()!=columns)row.removeAllViews();for(int col=0;col<columns;col++){int index=(position-1)*columns+col;View old=row.getChildCount()>col?row.getChildAt(col):null,cell;
            if(index<folders.size()){Models.FolderNode folder=folders.get(index);cell=CoverCards.bind(activity,old,row,0,folder.name,folder.totalCount+" 张",folder.coverUri);cell.setVisibility(View.VISIBLE);AlbumSelection.mark(cell,selection.selected.contains(folder.path));cell.setOnClickListener(v->{if(selection.active())((GalleryActivity)activity).selectFolder(folder);else if(((GalleryActivity)activity).breadcrumb!=null)((GalleryActivity)activity).navigateFolder(folder.path);else activity.startActivity(new Intent(activity,GalleryActivity.class).putExtra("mode","folder").putExtra("folderPath",folder.path).putExtra("title",folder.name));});cell.setOnLongClickListener(v->{((GalleryActivity)activity).selectFolder(folder);return true;});}
            else{cell=old==null?new View(activity):old;cell.setVisibility(View.INVISIBLE);cell.setOnClickListener(null);cell.setOnLongClickListener(null);}
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,side,1);if(col+1<columns)p.rightMargin=gap;cell.setLayoutParams(p);if(cell!=old){if(old!=null)row.removeViewAt(col);row.addView(cell,col);}
        }return row;
    }
}
