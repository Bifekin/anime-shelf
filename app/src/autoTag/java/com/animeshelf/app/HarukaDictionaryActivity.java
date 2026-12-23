package com.animeshelf.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.animeshelf.app.HarukaDictionaryIndex.Entry;
import com.animeshelf.app.HarukaDictionaryIndex.QueryMode;
import java.io.IOException;
import java.util.List;

public final class HarukaDictionaryActivity extends BaseGalleryActivity {
    @Override boolean browsingPage(){return true;}
    private static final String[] LABELS={"智能双语","中查英","英查中"};
    private static final String[] HINTS={"输入中文或英文标签","输入中文翻译查英文标签","输入英文标签查中文翻译"};
    private QueryMode mode=QueryMode.AUTO;
    private final Results adapter=new Results();
    private final Runnable submit=this::search;
    private volatile int generation;
    private EditText input;
    private LinearLayout modes;
    private RecyclerView list;
    private TextView status;

    private int dp(int value){return Ui.dp(this,value);}

    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);
        super.onCreate(state);
        LinearLayout root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(getColor(R.color.settings_background));
        setContentView(root);
        SettingsUi.chrome(this,root);
        root.addView(SettingsUi.toolbar(this,"Haruka 翻译词典"));

        LinearLayout panel=TagUi.column(this);
        Ui.themePanel(panel,getColor(R.color.surface));
        panel.setPadding(dp(14),dp(12),dp(14),dp(10));
        root.addView(panel,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout search=new LinearLayout(this);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setBackground(Ui.roundRect(getColor(R.color.surface2),dp(12)));
        panel.addView(search,new LinearLayout.LayoutParams(-1,-2));
        input=new EditText(this);
        input.setSingleLine();
        input.setTextSize(15);
        input.setTextColor(getColor(R.color.text));
        input.setHintTextColor(getColor(R.color.muted));
        input.setBackground(null);
        input.setPadding(dp(12),dp(8),0,dp(8));
        input.setMinHeight(dp(48));
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        input.setOnEditorActionListener((v,action,event)->{schedule(0);return true;});
        search.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        var clear=ToolbarIcons.button(this,"close","清空搜索",()->input.setText(""));
        search.addView(clear);
        modes=new LinearLayout(this);
        modes.setPadding(0,dp(8),0,dp(8));
        panel.addView(modes,new LinearLayout.LayoutParams(-1,-2));
        status=Ui.muted(this,"正在加载离线词典…");
        Ui.themeText(status,getColor(R.color.surface));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        panel.addView(status);
        list=new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setItemAnimator(null);
        list.setAdapter(adapter);
        list.setPadding(dp(12),dp(4),dp(12),dp(12));
        list.setClipToPadding(false);
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        if(state!=null){
            mode=QueryMode.valueOf(state.getString("mode","AUTO"));
            input.setText(state.getString("query",""));
            input.setSelection(input.length());
        }
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){schedule(text.length()==0?0:120);}
        });
        selectMode(mode);
    }

    private void selectMode(QueryMode selected){
        mode=selected;
        input.setHint(HINTS[mode.ordinal()]);
        modes.removeAllViews();
        for(QueryMode choice:QueryMode.values()){
            TextView chip=SettingsUi.capsuleChip(this,LABELS[choice.ordinal()],choice==mode,0,false,
                    ()->selectMode(choice));
            chip.setSelected(choice==mode);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(2),0,dp(2),0);
            var params=new LinearLayout.LayoutParams(0,dp(40),1);
            if(choice!=QueryMode.AUTO)params.setMarginStart(dp(6));
            modes.addView(chip,params);
        }
        schedule(0);
    }

    private void schedule(int delay){
        generation++;
        input.removeCallbacks(submit);
        if(delay==0)search();
        else input.postDelayed(submit,delay);
    }

    private void search(){
        int token=generation;
        String term=input.getText().toString().trim();
        QueryMode selected=mode;
        var context=getApplicationContext();
        TaskUi.interactionWorker.execute(()->{
            if(token!=generation)return;
            try{
                var index=HarukaDictionaryIndex.load(context);
                if(token!=generation)return;
                var result=index.search(term,selected);
                runOnUiThread(()->{
                    if(token!=generation||isFinishing()||isDestroyed())return;
                    adapter.rows=result.entries();
                    adapter.direction=selected;
                    adapter.notifyDataSetChanged();
                    if(!adapter.rows.isEmpty())list.scrollToPosition(0);
                    String count=String.format(java.util.Locale.CHINA,"%,d",result.total());
                    status.setText(term.isEmpty()?"离线词典 · "+count+" 条源标签 · 点按复制英文，长按复制中文"
                            :result.total()==0?"没有匹配的标签，试试其他关键词或切换查询模式"
                            :"共匹配 "+count+" 条"+(result.total()>adapter.rows.size()?"，显示前 "+adapter.rows.size()+" 条":""));
                });
            }catch(IOException|NumberFormatException failure){
                runOnUiThread(()->{
                    if(token==generation&&!isFinishing()&&!isDestroyed())
                        status.setText("无法读取内置词典，请检查应用安装包");
                });
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putString("mode",mode.name());
        state.putString("query",input.getText().toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy(){
        generation++;
        if(input!=null)input.removeCallbacks(submit);
        super.onDestroy();
    }

    private void copy(String text,boolean chinese){
        if(text.isEmpty()){Ui.toast(this,"该标签暂无中文译文");return;}
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Haruka",text));
        Ui.toast(this,chinese?"已复制中文译文":"已复制英文标签");
    }

    private final class Row extends RecyclerView.ViewHolder {
        final TextView title=Ui.title(HarukaDictionaryActivity.this,"",16);
        final TextView subtitle=Ui.muted(HarukaDictionaryActivity.this,"");
        final TextView category=Ui.muted(HarukaDictionaryActivity.this,"");
        Entry entry;
        Row(LinearLayout card){
            super(card);
            var params=new RecyclerView.LayoutParams(-1,-2);
            params.topMargin=dp(8);
            card.setLayoutParams(params);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(14),dp(12),dp(14),dp(12));
            card.setBackground(Ui.roundRect(getColor(R.color.surface),dp(12)));
            int surface=getColor(R.color.surface);
            Ui.themePanel(card,surface);
            Ui.themeText(title,surface);
            Ui.themeText(subtitle,surface);
            var lines=TagUi.column(HarukaDictionaryActivity.this);
            lines.setPadding(0,0,dp(10),0);
            lines.addView(title);
            subtitle.setTextSize(14);
            subtitle.setPadding(0,dp(4),0,0);
            lines.addView(subtitle);
            card.addView(lines,new LinearLayout.LayoutParams(0,-2,1));
            category.setBackground(Ui.roundRect(getColor(R.color.surface2),dp(9)));
            category.setPadding(dp(8),dp(4),dp(8),dp(4));
            card.addView(category);
            card.setFocusable(true);
            card.setOnClickListener(v->copy(entry.english(),false));
            card.setOnLongClickListener(v->{copy(entry.chinese(),true);return true;});
        }
    }

    private final class Results extends RecyclerView.Adapter<Row>{
        List<Entry> rows=List.of();
        QueryMode direction=QueryMode.AUTO;
        @Override public int getItemCount(){return rows.size();}
        @NonNull @Override public Row onCreateViewHolder(@NonNull ViewGroup parent,int type){
            return new Row(new LinearLayout(parent.getContext()));
        }
        @Override public void onBindViewHolder(@NonNull Row row,int position){
            Entry entry=rows.get(position);
            row.entry=entry;
            boolean zhFirst=direction==QueryMode.ZH_TO_EN;
            String zh=entry.chinese().isEmpty()?"暂无中文译文":entry.chinese();
            row.title.setText(zhFirst?zh:entry.english());
            row.subtitle.setText(zhFirst?entry.english():zh);
            row.category.setText(switch(entry.category()){
                case 0 -> "通用";
                case 1 -> "画师";
                case 4 -> "角色";
                case 9 -> "分级";
                default -> "其他";
            });
        }
    }
}
