package com.animeshelf.app;
import android.app.*;
import android.database.Cursor;
import android.os.Handler;
import android.view.View;
import android.widget.*;
import android.text.*;
import java.util.*;
import java.util.function.Consumer;

public final class TagPicker {
    public static void choose(Activity a,Consumer<String> selected){
        LinearLayout layout=new LinearLayout(a);layout.setOrientation(LinearLayout.VERTICAL);
        final long[] group={TagGroups.ALL};Button groupButton=Ui.button(a,"全部标签 ▾");layout.addView(groupButton);
        EditText search=new EditText(a);search.setHint("搜索标签或别名");search.setTextColor(a.getColor(R.color.text));layout.addView(search);
        ListView list=new ListView(a);layout.addView(list,new LinearLayout.LayoutParams(-1,Ui.dp(a,320)));
        List<String> names=new ArrayList<>();ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,names);list.setAdapter(adapter);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("选择标签").setView(layout).setNegativeButton("取消",null).create();
        final int[] generation={0};Handler h=new Handler(a.getMainLooper());
        Runnable load=()->{
            int token=++generation[0];String text=search.getText().toString();
            TaskUi.worker.execute(()->{
                List<String> found=new ArrayList<>();
                for(Models.Tag t:new TagGroups(AppDatabase.get(a)).tags(group[0],text,200))found.add(t.name);
                a.runOnUiThread(()->{if(token==generation[0]&&!a.isFinishing()){names.clear();names.addAll(found);adapter.notifyDataSetChanged();}});
            });
        };
        groupButton.setOnClickListener(v->TagGroupUi.chooseFilter(a,id->{group[0]=id;groupButton.setText(TagGroupUi.label(a,id)+" ▾");load.run();}));
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){h.removeCallbacks(load);h.postDelayed(load,120);}
            public void afterTextChanged(Editable e){}});
        list.setOnItemClickListener((v,view,i,id)->{selected.accept(names.get(i));d.dismiss();});d.setOnDismissListener(v->{generation[0]++;h.removeCallbacks(load);});
        d.show();load.run();
    }
}
