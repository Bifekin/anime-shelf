package com.animeshelf.app;
import android.app.*;
import android.text.InputType;
import android.widget.*;
import java.util.*;

public final class RenameDialog {
    static EditText field(Activity a,LinearLayout body,String label,String value,boolean numeric){
        body.addView(Ui.muted(a,label));EditText input=new EditText(a);input.setTextColor(a.getColor(R.color.text));input.setSingleLine(true);input.setText(value);if(numeric)input.setInputType(InputType.TYPE_CLASS_NUMBER);body.addView(input,new LinearLayout.LayoutParams(-1,Ui.dp(a,48)));return input;
    }
    public static void show(Activity a,List<Long> ids){
        ScrollView scroll=new ScrollView(a);LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(a,20),Ui.dp(a,12),Ui.dp(a,20),Ui.dp(a,12));scroll.addView(body);
        EditText pattern=field(a,body,"名称模板（自动保留文件后缀）","{name}",false);Button insert=Ui.button(a,"插入变量");body.addView(insert);
        String[] labels={"原文件名","计数器","当前日期","当前时间","拍摄日期（缺失用修改日期）","图片宽度","图片高度","所属文件夹","评分"};String[] keys={"{name}","{n}","{date}","{time}","{takenDate}","{width}","{height}","{folder}","{rating}"};
        insert.setOnClickListener(v->new AlertDialog.Builder(a).setTitle("插入变量").setItems(labels,(d,n)->{int position=Math.max(0,pattern.getSelectionStart());pattern.getText().insert(position,keys[n]);}).show());
        EditText start=field(a,body,"计数起点","1",true),step=field(a,body,"计数步长","1",true),digits=field(a,body,"补零位数（0–12）","4",true);
        body.addView(Ui.muted(a,"例如：作品_{n}_{name}\n先检查全部目标名称和冲突，再开始逐张处理。"));
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("批量重命名 · "+ids.size()+" 张").setView(scroll).setPositiveButton("预览",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(-1).setOnClickListener(v->{
            try{
                RenameSpec spec=new RenameSpec();spec.pattern=pattern.getText().toString();spec.start=Long.parseLong(start.getText().toString());spec.step=Long.parseLong(step.getText().toString());spec.digits=Integer.parseInt(digits.getText().toString());if(spec.start<0||spec.step<1||spec.digits<0||spec.digits>12)throw new IllegalArgumentException("请检查起点、步长和补零位数");
                dialog.dismiss();TaskUi.load(a,"检查重命名冲突",()->RenamePlan.preview(a,ids,spec),plan->{
                    String[] names=new String[plan.entries.size()];for(int i=0;i<names.length;i++){RenamePlan.Entry row=plan.entries.get(i);names[i]=row.before+"\n→ "+row.after+(row.changed?"":"（不变）");}
                    new AlertDialog.Builder(a).setTitle("重命名预览 · "+names.length+" 张").setItems(names,null).setPositiveButton("开始重命名",(d,n)->TaskUi.load(a,"记录重命名任务",()->FileJobs.get(a).createRename(plan),id->FileJobsActivity.open(a,id,true))).setNegativeButton("取消",null).show();
                });
            }catch(Exception error){Ui.toast(a,"请输入有效的计数参数");}
        }));dialog.show();
    }
}
