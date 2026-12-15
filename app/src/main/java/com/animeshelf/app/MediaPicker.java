package com.animeshelf.app;
import android.app.*;
import android.widget.*;
import android.text.*;
import android.os.Handler;
import java.util.*;
import java.util.function.Consumer;

final class MediaPicker {
    static void chooseCover(Activity a,LibraryQuery base,Consumer<Models.MediaItem> callback){new CoverPicker(a,base,callback).show();}
    static void choose(Activity a,LibraryQuery base,Consumer<Models.MediaItem> callback){
        LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);EditText input=new EditText(a);input.setHint("搜索文件名或标签");body.addView(input);
        ListView list=new ListView(a);body.addView(list,new LinearLayout.LayoutParams(-1,Ui.dp(a,360)));
        List<Models.MediaItem> items=new ArrayList<>();List<String> names=new ArrayList<>();ArrayAdapter<String> adapter=new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,names);list.setAdapter(adapter);
        AlertDialog dialog=new GalleryDialogBuilder(a).setTitle("选择图片").setView(body).setNegativeButton("取消",null).create();
        Handler handler=new Handler(a.getMainLooper());int[] seq={0};Runnable search=()->{
            int token=++seq[0];LibraryQuery q=LibraryQuery.parse(base.json());q.text=input.getText().toString();
            TaskUi.worker.execute(()->{
                List<Models.MediaItem> result=q.page(AppDatabase.get(a),0,200);
                a.runOnUiThread(()->{if(token==seq[0]&&!a.isFinishing()){items.clear();items.addAll(result);names.clear();for(Models.MediaItem m:result)names.add(m.name);adapter.notifyDataSetChanged();}});
            });
        };
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int aft){}public void afterTextChanged(Editable e){}
            public void onTextChanged(CharSequence s,int st,int before,int c){handler.removeCallbacks(search);handler.postDelayed(search,150);}});
        list.setOnItemClickListener((v,w,i,id)->{callback.accept(items.get(i));dialog.dismiss();});dialog.setOnDismissListener(v->{seq[0]++;handler.removeCallbacks(search);});dialog.show();search.run();
    }
}
