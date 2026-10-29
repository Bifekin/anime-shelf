package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.widget.*;
import java.util.*;

public final class MetadataStatusActivity extends BaseGalleryActivity {
    LinearLayout body;int page;boolean loading;
    @Override public void onCreate(Bundle saved){Ui.prepare(this);super.onCreate(saved);page=saved==null?0:saved.getInt("page");LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);root.addView(Ui.toolbar(this,"元数据保存状态",null,null));root.addView(MetadataSave.bar(this,this::reload));Button permission=Ui.button(this,"授权文件写入");permission.setOnClickListener(v->FilePermissionUi.explain(this,()->startActivity(new Intent(this,ToolsActivity.class).putExtra("grant",true))));root.addView(permission);ScrollView scroll=new ScrollView(this);body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(16,12,16,16);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);Ui.blueChrome(this,root);}
    @Override protected void onResume(){super.onResume();reload();}
    @Override protected void onSaveInstanceState(Bundle out){out.putInt("page",page);super.onSaveInstanceState(out);}
    void reload(){if(body==null||loading)return;loading=true;TaskUi.load(this,"读取保存状态",()->MetadataSave.rows(this,page*100,101),rows->{loading=false;body.removeAllViews();if(rows.isEmpty())body.addView(Ui.muted(this,page==0?"没有未保存的改动":"本页已处理完，可返回上一页。"));LinearLayout nav=new LinearLayout(this);Button previous=Ui.button(this,"上一页"),next=Ui.button(this,"下一页");previous.setEnabled(page>0);next.setEnabled(rows.size()>100);nav.addView(previous);nav.addView(next);body.addView(nav);previous.setOnClickListener(v->{page--;reload();});next.setOnClickListener(v->{page++;reload();});for(MetadataSave.Row row:rows.subList(0,Math.min(100,rows.size()))){String state="CONFLICT".equals(row.status)?"需要核对":"FAILED".equals(row.status)?"保存失败":"WAITING_FILE".equals(row.status)?"等待文件任务":"等待保存";LinearLayout item=MenuUi.row(this,MenuUi.entry(row.name,"file",state+" · "+row.error,""));body.addView(item);item.setOnClickListener(v->new AlertDialog.Builder(this).setTitle(row.name).setMessage(state+"\n\n"+row.error).setPositiveButton("比较并处理",(d,n)->startActivity(new Intent(this,ToolsActivity.class).putExtra("resolveMetadata",row.id))).setNegativeButton("关闭",null).show());}});}
}
