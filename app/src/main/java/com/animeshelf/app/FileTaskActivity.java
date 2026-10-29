package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.*;
import java.util.*;

public class FileTaskActivity extends BaseGalleryActivity {
    List<Long> ids;boolean move;EditText pattern;
    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        move=saved!=null&&saved.getBoolean("move",false);
        try{ids=SelectionStore.read(this,getIntent().getStringExtra("selection"));}catch(Exception e){Ui.toast(this,"选择记录已失效");finish();return;}
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setBackgroundColor(getColor(R.color.ink));body.setFitsSystemWindows(true);body.addView(Ui.toolbar(this,"文件操作",null,null));Ui.blueChrome(this,body);
        ScrollView scroll=new ScrollView(this);LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,12),Ui.dp(this,20));scroll.addView(content);body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView selected=Ui.muted(this,"已选 "+ids.size()+" 张 · 图片与标注文件一起处理");selected.setPadding(Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,12),Ui.dp(this,20));content.addView(selected);
        String[] labels={"复制到其他目录","移动到其他目录","批量重命名","新建文件夹"},icons={"copy","folder","edit","folder"},hints={"保留原位置，创建一份副本","一起移动图片与 XMP","先预览名称，再确认执行","在所选位置创建文件夹"};
        for(int index=0;index<labels.length;index++){String label=labels[index];
            LinearLayout b=MenuUi.row(this,MenuUi.entry(label,icons[index],hints[index],""));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=Ui.dp(this,8);content.addView(b,lp);
            b.setOnClickListener(v->{
                if(label.startsWith("复制")||label.startsWith("移动")){move=label.startsWith("移动");chooseDirectory(41);}
                else if(label.startsWith("批量"))rename();
                else if(label.startsWith("新建"))chooseDirectory(42);
                else finish();
            });
        }setContentView(body);
        if(saved==null){String action=getIntent().getStringExtra("action");if("copy".equals(action)||"move".equals(action)){move="move".equals(action);chooseDirectory(41);}else if("rename".equals(action))rename();}
    }
    void chooseDirectory(int request){
        Intent it=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(it,request);
    }
    void rename(){RenameDialog.show(this,ids);}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null)return;
        StorageAccess storage=new StorageAccess(this);try{storage.grant(data);}catch(Exception e){Ui.toast(this,e.getMessage());return;}
        Uri tree=data.getData();StorageAccess.Ref dir=new StorageAccess.Ref(DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree)),null);
        if(request==42){Ui.input(this,"新建文件夹","文件夹名","",name->TaskUi.run(this,"新建文件夹",p->{new FileOperations(this).directory(dir,name);return "已创建";},null));return;}
        if(request!=41)return;
        final boolean requestedMove=move;
        TaskUi.load(this,"记录文件任务",()->FileJobs.get(this).create(requestedMove?"MOVE":"COPY",ids,dir),id->FileJobsActivity.open(this,id,true));
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putBoolean("move",move);super.onSaveInstanceState(out);}
}
