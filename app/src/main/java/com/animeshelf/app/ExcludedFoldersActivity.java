package com.animeshelf.app;

import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.widget.*;

public final class ExcludedFoldersActivity extends BaseGalleryActivity {
    private static final int PICK_EXCLUDED=1,PICK_INCLUDED=2;
    private AppDatabase db;
    private LinearLayout rules;
    private MediaScanner paths;

    @Override public void onCreate(Bundle state){
        Ui.prepare(this);
        super.onCreate(state);
        db=AppDatabase.get(this);
        paths=new MediaScanner(this,db);

        LinearLayout page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        page.addView(SettingsUi.toolbar(this,"排除文件夹"));

        ScrollView scroll=new ScrollView(this);
        Ui.themeOverlay(scroll,GalleryTone.of(this).settings);
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.addView(option("排除以「.」开头的文件夹",FolderRules.DOT_DIRECTORIES));
        body.addView(option("排除以「.」开头的文件",FolderRules.DOT_FILES));
        rules=new LinearLayout(this);
        rules.setOrientation(LinearLayout.VERTICAL);
        body.addView(rules);
        scroll.addView(body);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        SettingsUi.chrome(this,page);
        showRules();
    }

    private CheckBox option(String title,String key){
        CheckBox check=new CheckBox(this);
        check.setPadding(Ui.dp(this,12),0,Ui.dp(this,12),0);
        check.setMinHeight(Ui.dp(this,44));
        check.setText(title);
        Ui.themeText(check,GalleryTone.of(this).settings);
        check.setChecked(FolderRules.excludeDot(this,key));
        check.setOnCheckedChangeListener((button,value)->{
            FolderRules.settings(this).edit().putBoolean(key,value).apply();
            update(()->{},!value);
        });
        return check;
    }

    private void showRules(){
        rules.removeAllViews();
        section("排除的文件夹","exclude","尚未添加排除文件夹");
        rules.addView(SettingsUi.row(this,"添加排除文件夹","从图库隐藏所选文件夹及其子目录，原文件保留",()->pick(PICK_EXCLUDED)));
        section("包含的文件夹","include",null);
        rules.addView(SettingsUi.row(this,"添加包含文件夹","只在该存储卷显示所选文件夹及其子目录",()->pick(PICK_INCLUDED)));
    }

    private void section(String title,String mode,String empty){
        rules.addView(SettingsUi.section(this,title));
        SettingsUi.divider(rules);
        String filter="exclude".equals(mode)?"mode IN ('exclude','exclude_direct')":"mode='include'";
        try(Cursor rows=db.getReadableDatabase().rawQuery(
                "SELECT id,volume,path,mode FROM folder_rules WHERE "+filter+" ORDER BY volume,path COLLATE NOCASE",null)){
            if(rows.getCount()==0&&empty!=null)rules.addView(SettingsUi.note(this,empty));
            while(rows.moveToNext())rule(rows.getLong(0),rows.getString(1),rows.getString(2),"exclude_direct".equals(rows.getString(3)));
        }
    }

    private void rule(long id,String volume,String relative,boolean direct){
        java.io.File folder=new java.io.File(paths.storageRoot(volume),relative);
        String name=relative.isEmpty()&&"primary".equals(volume)?"内部存储":folder.getName();
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this,12),0,Ui.dp(this,4),0);
        row.setMinimumHeight(Ui.dp(this,58));
        ImageView icon=new ImageView(this);
        icon.setImageDrawable(new ToolbarIcons.Icon("folder",getColor(R.color.settings_secondary)));
        row.addView(icon,new LinearLayout.LayoutParams(Ui.dp(this,24),Ui.dp(this,24)));
        LinearLayout labels=new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(Ui.dp(this,10),Ui.dp(this,8),0,Ui.dp(this,8));
        TextView path=Ui.muted(this,folder.getAbsolutePath()+(direct?"\n仅直属媒体":""));
        path.setTextColor(getColor(R.color.settings_secondary));
        path.setTextSize(12);
        TextView heading=Ui.title(this,name,16);
        Ui.themeText(heading,GalleryTone.of(this).settings);
        Ui.themeText(path,GalleryTone.of(this).settings);
        labels.addView(heading);
        labels.addView(path);
        row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton more=ToolbarIcons.button(this,"more","管理 "+name,()->{});
        more.setOnClickListener(v->ToolbarChoices.choose(this,more,new String[]{"删除"},-1,Gravity.END,null,
                n->update(()->db.getWritableDatabase().delete("folder_rules","id=?",new String[]{Long.toString(id)}),false)));
        row.addView(more);
        rules.addView(row);
        SettingsUi.divider(rules);
    }

    private void pick(int request){
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),request);
    }

    static ScanFolder selectedFolder(Uri uri){
        if(uri==null||!FolderRules.STORAGE_PROVIDER.equals(uri.getAuthority())||!DocumentsContract.isTreeUri(uri))
            throw new IllegalArgumentException("请选择本机存储或存储卡上的文件夹");
        ScanFolder folder=ScanFolder.fromDocument(DocumentsContract.getTreeDocumentId(uri));
        if(folder==null||!folder.volume.matches("[a-z0-9_-]+"))
            throw new IllegalArgumentException("无法识别此文件夹的位置");
        return folder;
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if((request!=PICK_EXCLUDED&&request!=PICK_INCLUDED)||result!=RESULT_OK||data==null)return;
        try{
            ScanFolder folder=selectedFolder(data.getData());
            String mode=request==PICK_EXCLUDED?"exclude":"include";
            update(()->db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO folder_rules(volume,path,mode) VALUES(?,?,?)",
                    new Object[]{folder.volume,folder.path.isEmpty()?"":FolderUtils.normalize(folder.path),mode}),false);
        }catch(IllegalArgumentException error){Ui.toast(this,error.getMessage());}
    }

    private void update(Runnable edit,boolean discover){
        TaskUi.notice(this,"更新图库范围",p->{
            synchronized(SidecarManager.LOCK){
                SQLiteDatabase sql=db.getWritableDatabase();
                sql.beginTransaction();
                try{
                    edit.run();
                    FolderRules.refresh(this,sql,null);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            return "图库范围已更新";
        },()->{
            showRules();
            if(discover)ScanService.requestFull(this);
        });
    }
}
