package com.animeshelf.app;

import android.app.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.*;

final class AlbumForm {
    static final class NameCheck implements TextWatcher {
        final Activity host;
        final AppDatabase db;
        final EditText input;
        final long own;
        final Supplier<Long> parent;
        int generation;
        final Runnable verify=this::verify;
        NameCheck(Activity host,AppDatabase db,EditText input,long own,Supplier<Long> parent){
            this.host=host;this.db=db;this.input=input;this.own=own;this.parent=parent;
            input.addTextChangedListener(this);
        }
        public void beforeTextChanged(CharSequence s,int a,int b,int c){}
        public void onTextChanged(CharSequence s,int a,int b,int c){}
        public void afterTextChanged(Editable text){changed();}
        void cancel(){generation++;input.removeCallbacks(verify);}
        void changed(){
            cancel();String text=input.getText().toString().trim();
            if(text.isEmpty()||text.length()>200){input.setError("相册名称应为 1–200 个字符");return;}
            input.setError(null);input.postDelayed(verify,180);
        }
        private void verify(){
            int n=generation;
            String name=input.getText().toString();
            Long target=parent.get();
            TaskUi.interactionWorker.execute(()->{
                String failure=null;
                try{AlbumOps.name(db,name,target,own);}catch(Exception e){failure=SidecarManager.message(e);}
                String message=failure;
                host.runOnUiThread(()->{
                    if(n==generation&&!host.isDestroyed()&&!host.isFinishing()&&Objects.equals(target,parent.get())
                            &&name.contentEquals(input.getText()))input.setError(message);
                });
            });
        }
    }

    private final GlobalSearchActivity host;
    private final AppDatabase db;
    private final SearchSpec spec;
    private final AlertDialog dialog;
    private final EditText name;
    private final Button position;
    private final NameCheck check;
    private final TextView error;
    private final BiConsumer<Long,String> saved;
    private Long parent;
    private String path;
    private boolean saving;
    private Dialog picker;
    private final CancellationSignal signal=new CancellationSignal();

    AlbumForm(GlobalSearchActivity host,AppDatabase db,SearchSpec spec,String initial,Bundle restore,BiConsumer<Long,String> saved){
        this.host=host;this.db=db;this.spec=SearchSpec.parse(spec.json());this.saved=saved;
        long id=restore==null?spec.parent:restore.getLong("parent");
        parent=id>0?Long.valueOf(id):null;
        SearchStyle ui=new SearchStyle(host);
        LinearLayout box=TagUi.column(host);box.setPadding(ui.dp(22),ui.dp(12),ui.dp(22),0);
        ScrollView scroll=new ScrollView(host);scroll.addView(box);
        box.addView(ui.text("名称",13,ui.muted,true));
        name=new EditText(host);name.setTag("albumName");name.setSingleLine();name.setHint("输入相册名称");
        name.setTextSize(16);name.setTextColor(ui.ink);name.setHintTextColor(ui.muted);
        name.setPadding(0,0,0,0);name.setBackground(null);name.setMinHeight(ui.dp(48));
        name.setText(restore==null?initial:restore.getString("name",""));name.selectAll();box.addView(name);
        ui.line(box,0);
        TextView label=ui.text("保存位置",13,ui.muted,true);
        label.setPadding(0,ui.dp(16),0,0);box.addView(label);
        position=ui.action(box,"读取位置…",this::choose);
        position.setTag("position");position.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        position.setPadding(0,ui.dp(6),0,ui.dp(6));position.setMinimumHeight(ui.dp(48));
        position.setBackground(null);position.setTextColor(ui.accent);
        position.setSingleLine(false);position.setMaxLines(4);position.setEllipsize(TextUtils.TruncateAt.END);
        position.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));ui.line(box,0);
        error=ui.text("",13,0xffcf4545,false);box.addView(error);
        box.addView(ui.text("随图库更新，保留排序、分组和折叠方式",13,ui.muted,false));
        check=new NameCheck(host,db,name,0,()->parent);
        dialog=new GalleryDialogBuilder(host).setTitle("保存为智能相册").setView(scroll)
                .setNegativeButton("取消",null).setPositiveButton("保存",null).show();
        ui.dialog(dialog);
        dialog.setOnDismissListener(d->{signal.cancel();check.cancel();if(picker!=null)picker.dismiss();});
        dialog.getButton(-1).setOnClickListener(v->submit());
        if(restore!=null&&restore.containsKey("path"))location(parent,restore.getString("path"));
        else if(parent==null)location(null,ScopeCatalog.HOME);
        else{
            Long expected=parent;
            TaskUi.interactionWorker.execute(()->{
                String result;
                try{result=ScopeCatalog.albumPath(db,expected);}catch(Exception ex){result=null;}
                String resolved=result;
                host.runOnUiThread(()->{if(active()&&path==null&&Objects.equals(parent,expected))location(expected,resolved);});
            });
        }
    }
    private boolean active(){return dialog.isShowing()&&!host.isDestroyed()&&!host.isFinishing();}
    void dismiss(){dialog.dismiss();}
    void saveState(Bundle out){
        if(!active()||saving)return;
        Bundle state=new Bundle();state.putString("name",name.getText().toString());
        state.putLong("parent",parent==null?0:parent);
        if(path!=null)state.putString("path",path);
        out.putBundle("albumForm",state);
    }
    private void location(Long id,String title){
        parent=id;path=title;position.setText((path==null?"位置失效，请重新选择":path)+"  ›");
        error.setText("");if(name.length()>0)check.changed();
    }
    private void choose(){
        TaskUi.loadRead(host,"读取相册",()->ScopeCatalog.albums(db,true),roots->{
            if(!active()||saving)return;
            Map<String,String> selected=path==null?Map.of():Map.of(parent==null?"0":parent.toString(),path);
            new ScopeCatalog(host,"选择保存位置",roots,selected,true,this::active,chosen->{
                var result=chosen.entrySet().iterator().next();
                location("0".equals(result.getKey())?null:Long.valueOf(result.getKey()),result.getValue());
            },d->picker=d);
        });
    }
    private void busy(boolean value){
        saving=value;dialog.setCancelable(!value);name.setEnabled(!value);position.setEnabled(!value);
        dialog.getButton(-1).setEnabled(!value);dialog.getButton(-2).setEnabled(!value);
        dialog.getButton(-1).setText(value?"保存中…":"保存");
    }
    private void submit(){
        if(saving)return;
        String next=name.getText().toString().trim();
        if(path==null){failed("请重新选择保存位置");return;}
        if(next.isEmpty()||next.length()>200){failed("相册名称应为 1–200 个字符");return;}
        Long target=parent;String expected=path;
        check.cancel();busy(true);
        TaskUi.interactionWorker.execute(()->{
            try{
                SmartRule rule=spec.rule(db,true);
                long created=QueryDefinition.save(db,rule,next,target,0,null,null,expected,signal);
                host.runOnUiThread(()->{if(active()){dialog.dismiss();saved.accept(created,next);}});
            }catch(Exception e){host.runOnUiThread(()->{if(active())failed(SidecarManager.message(e));});}
        });
    }
    private void failed(String reason){
        busy(false);error.setText(reason);
        if(reason.contains("名称")||reason.contains("同名"))name.setError(reason);
        Ui.toast(host,reason);
    }
}