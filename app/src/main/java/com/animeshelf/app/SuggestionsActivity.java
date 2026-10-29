package com.animeshelf.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SuggestionsActivity extends BaseGalleryActivity {

    private AppDatabase db;
    private SidecarManager sidecar;
    private SuggestionAdapter adapter;
    private ListView list;
    private View empty;
    private TextView subtitle;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_suggestions);
        Ui.blueChrome(this,((android.view.ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        subtitle = findViewById(R.id.subtitle);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> load());
        ((TextView)findViewById(R.id.btnAcceptHigh)).setText("按标签批量审核");
        findViewById(R.id.btnAcceptHigh).setOnClickListener(v -> Ui.input(this,"批量审核","待确认标签名称","",this::reviewTag));

        adapter = new SuggestionAdapter(this, new SuggestionAdapter.Listener() {
            @Override public void onAccept(Models.Suggestion s) {
                TaskUi.worker.execute(()->{try{new LibraryOps(SuggestionsActivity.this).edit(java.util.Collections.singletonList(s.mediaId),"审核-"+java.util.UUID.randomUUID(),id->db.acceptSuggestion(s.id),null);MetadataQueue.changed(SuggestionsActivity.this);}catch(Exception e){runOnUiThread(()->Ui.toast(SuggestionsActivity.this,e.getMessage()));}});
                adapter.remove(s);
                updateEmpty();
            }

            @Override public void onReject(Models.Suggestion s) {
                db.rejectSuggestion(s.id);
                adapter.remove(s);
                updateEmpty();
            }
        });
        list.setAdapter(adapter);
        load();
    }

    private void load() {
        io.execute(() -> {
            List<Models.Suggestion> listData = db.getPendingSuggestions(500);
            runOnUiThread(() -> {
                adapter.setItems(listData);
                subtitle.setText(listData.size() + " / "+db.getPendingSuggestionCount()+" 条待确认 · 长按标签批量审核");
                updateEmpty();
            });
        });
    }

    private void updateEmpty() {
        boolean e = adapter.getCount() == 0;
        empty.setVisibility(e ? View.VISIBLE : View.GONE);
        list.setVisibility(e ? View.GONE : View.VISIBLE);
    }

    public void reviewTag(String tag){
        if(tag==null||tag.trim().isEmpty())return;
        TaskUi.load(this,"读取建议",()->{
            List<long[]> ids=new ArrayList<>();
            try(android.database.Cursor q=db.getReadableDatabase().rawQuery("SELECT s.id,s.media_id FROM suggestions s JOIN media m ON m.id=s.media_id WHERE s.status='PENDING' AND s.tag_name=? AND m.deleted=0 AND m.excluded=0",new String[]{tag.trim()})){
                while(q.moveToNext())ids.add(new long[]{q.getLong(0),q.getLong(1)});
            }return ids;
        },ids->new android.app.AlertDialog.Builder(this).setTitle(tag+" · "+ids.size()+" 条")
            .setMessage("接受后才写入正式标签和 XMP。拒绝过的建议不会因重复运行而再次出现。")
            .setPositiveButton("接受此标签全部建议",(d,n)->TaskUi.run(this,"接受标签建议",p->{
                String group="审核-"+java.util.UUID.randomUUID();LibraryOps ops=new LibraryOps(this);int done=0;
                for(long[] row:ids){p.check();ops.edit(java.util.Collections.singletonList(row[1]),group,id->db.acceptSuggestion(row[0]),p);p.set("已处理 "+(++done)+" / "+ids.size());}
                MetadataQueue.changed(this);return "已接受 "+done+" 条";
            },this::load))
            .setNeutralButton("拒绝此标签全部建议",(d,n)->TaskUi.run(this,"拒绝标签建议",p->{for(long[] row:ids){p.check();db.rejectSuggestion(row[0]);}return "已拒绝 "+ids.size()+" 条";},this::load))
            .setNegativeButton("取消",null).show());
    }
    @Override protected void onDestroy(){io.shutdownNow();super.onDestroy();}
}
