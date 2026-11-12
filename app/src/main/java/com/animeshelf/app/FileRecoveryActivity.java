package com.animeshelf.app;

import android.content.Intent;
import android.database.Cursor;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class FileRecoveryActivity extends BaseGalleryActivity {
    private TextView status;
    private LinearLayout recover,stop;
    private TaskUi.Progress running;

    @Override public void onCreate(Bundle state){
        Ui.prepare(this);super.onCreate(state);
        LinearLayout page=TagUi.column(this);
        page.setFitsSystemWindows(true);
        page.addView(SettingsUi.toolbar(this,"恢复未完成的文件操作"));
        ScrollView scroll=new ScrollView(this);
        LinearLayout body=TagUi.column(this);
        body.addView(SettingsUi.section(this,"核对与恢复"));
        body.addView(SettingsUi.note(this,"检查中断的复制、移动、重命名及回收站操作。尚未提交的操作会尝试清理临时副本；已提交的操作会先核验目标文件，再继续清理源文件。文件已变化或无法核实时会停止，保留文件供核对。"));
        status=SettingsUi.note(this,"");
        body.addView(status);
        recover=SettingsUi.row(this,"开始恢复","按操作记录逐项核对，完成后在这里显示结果",this::startRecovery);
        body.addView(recover);
        stop=SettingsUi.row(this,"安全停止","完成当前安全步骤后停止",()->{
            if(running!=null){running.cancelled=true;status.setText("正在安全停止…");}
        });
        stop.setVisibility(android.view.View.GONE);
        body.addView(stop);
        SettingsUi.divider(body);
        body.addView(SettingsUi.row(this,"文件任务","查看各项任务详情，处理冲突或重试",()->startActivity(new Intent(this,FileJobsActivity.class))));
        scroll.addView(body);page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);SettingsUi.chrome(this,page);
        showStatus("");
    }

    private void showStatus(String result){
        int count;
        try(Cursor rows=AppDatabase.get(this).getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM file_journal WHERE "+FileOperations.RECOVERABLE,null)){
            rows.moveToFirst();count=rows.getInt(0);
        }
        status.setText((result.isEmpty()?"":result+"\n")+"待核对 "+count+" 项");
    }

    private void startRecovery(){
        if(running!=null)return;
        TaskUi.Progress progress=new TaskUi.Progress(null,null);
        running=progress;
        recover.setVisibility(android.view.View.GONE);stop.setVisibility(android.view.View.VISIBLE);
        status.setText("正在核对文件记录…");
        TaskUi.worker.execute(()->{
            String message;
            try{
                int count=new FileOperations(this).recover(progress);
                message=count==0?"没有需要恢复的操作":"已处理 "+count+" 项操作";
            }catch(Exception error){
                message=progress.cancelled?"已停止，已完成的步骤保留":"恢复已停止："+SidecarManager.message(error);
            }
            String result=message;
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                running=null;
                stop.setVisibility(android.view.View.GONE);recover.setVisibility(android.view.View.VISIBLE);
                showStatus(result);
            });
        });
    }
}
