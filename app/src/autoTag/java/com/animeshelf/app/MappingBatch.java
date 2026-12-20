package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import java.io.IOException;
import java.util.*;
import com.animeshelf.app.MappingIndex.Word;
import com.animeshelf.app.MappingStore.Snapshot;

/** Short-lived, read-only data for one recommendation selection. Never fall back to the library. */
final class MappingBatch {
    private final AssistMappingActivity a;
    private final AssistMappingManager session;
    private final String token;
    private final long epoch;
    private volatile int generation;
    private Snapshot source;
    private MappingHits hits;
    private boolean loading,active;
    private AlertDialog progress;
    private MappingSamples samples;
    private int offset;

    MappingBatch(AssistMappingActivity activity){
        a=activity;
        session=a.session;
        Intent i=a.getIntent();
        token=session.store.engine.name().equals(i.getStringExtra("assistEngine"))?i.getStringExtra("selection"):null;
        epoch=i.getLongExtra("libraryEpoch",-1);
    }

    boolean available(){
        return token!=null&&!token.isEmpty()&&epoch>=0&&epoch==session.store.library.fileEpoch();
    }
    MappingHits cached(){
        return active&&source==session.snapshot?hits:null;
    }
    MappingHits result(){
        MappingHits data=cached();
        return data!=null&&data.current()?data:null;
    }
    boolean allowed(Word word){
        if(word.type()==4||!available())return false;
        var data=session.snapshot;
        var target=data.link(word.key()).effective();
        return !data.ignoredFeatures.contains(word.key())&&(target==null||!data.ignoredTags.contains(target.id()));
    }

    void resume(){
        active=true;
        if(a.page().batch&&session.index!=null&&!session.busy)a.query(true);
    }
    void pause(){
        active=false;
        invalidate();
    }
    void trim(){
        if(!a.page().batch&&samples==null&&!loading)invalidate();
    }
    void invalidate(){
        boolean wasShowing=hits!=null||loading;
        cancel();
        hits=null;
        source=null;
        if(wasShowing)a.dialogs.closeWord();
        a.clearBatchRows();
    }
    void checkRevision(){
        MappingHits data=hits;
        if(data==null||session.busy)return;
        if(!data.current()){invalidate();return;}
        TaskUi.recommendationWorker.execute(()->{
            boolean valid;
            try{valid=data.valid();}catch(RuntimeException e){valid=false;}
            if(!valid)session.main.post(()->{if(data==hits)invalidate();});
        });
    }
    void cancel(){
        generation++;
        loading=false;
        dismissProgress();
        if(samples!=null)samples.close();
    }

    void load(Word preview){
        if(!active)return;
        if(!available()){
            fail("推荐选区已失效，请从推荐页重新进入");
            return;
        }
        if(loading&&preview==null&&source==session.snapshot)return;
        cancel();
        var mapping=session.snapshot;
        MappingHits prior=hits!=null&&source!=mapping&&hits.current()?hits:null;
        source=mapping;
        hits=null;
        loading=true;
        int ticket=generation;
        if(preview!=null){
            progress=new GalleryDialogBuilder(a).setTitle("查看样图").setMessage("正在统计本批特征…")
                    .setNegativeButton("取消",(d,w)->cancel()).show();
            progress.setOnCancelListener(d->cancel());
        }
        TaskUi.recommendationWorker.execute(()->{
            try{
                if(ticket!=generation)return;
                List<Long> ids=SelectionStore.read(session.store.library.context(),token);
                if(ids.isEmpty())throw new IOException("选区为空");
                if(prior!=null&&!prior.sameSelection(ids))throw new IOException("选区已变化");
                long[] last={0};
                MappingHits next=prior==null?MappingHits.load(session.store,ids,mapping,()->ticket!=generation,n->{
                    long now=android.os.SystemClock.uptimeMillis();
                    if(last[0]!=0&&now-last[0]<120)return;
                    last[0]=now;
                    session.main.post(()->{
                        if(ticket!=generation||!loading)return;
                        String text="正在统计本批特征  "+n+" / "+ids.size();
                        if(progress!=null)progress.setMessage(text);
                        else if(a.page().batch)a.batchMessage(text,false);
                    });
                }):prior.remap(mapping,()->ticket!=generation);
                session.main.post(()->{
                    if(ticket!=generation)return;
                    loading=false;
                    dismissProgress();
                    if(!next.current()||!available()||mapping!=session.snapshot){
                        fail("本批数据已变化");
                        return;
                    }
                    hits=next;
                    if(preview!=null)show(preview);
                    else if(a.page().batch)a.query(true);
                });
            }catch(Exception e){
                session.main.post(()->{if(ticket==generation)fail(e instanceof IOException?
                        "选区不可用，请从推荐页重新进入":"本批数据已变化或读取失败，请重新读取");});
            }
        });
    }

    private void dismissProgress(){
        if(progress!=null){progress.dismiss();progress=null;}
    }
    private void fail(String message){
        cancel();
        hits=null;
        if(a.page().batch){
            a.remember();
            a.batchMessage(message,true);
        }
        else Ui.toast(a,message);
    }

    void show(Word word){
        if(!active||!a.ready()||!allowed(word))return;
        MappingHits data=result();
        if(data==null){load(word);return;}
        int total=data.count(word.key());
        if(total==0){
            Ui.toast(a,data.recognized==0?"本批暂无有效识别结果":"本批没有该特征的可用样图");
            return;
        }
        cancel();
        offset=0;
        samples=new MappingSamples(a,word,data,()->more(data,word),()->{generation++;samples=null;});
        more(data,word);
    }

    private void more(MappingHits data,Word word){
        int ticket=++generation;
        int start=offset;
        int amount=Math.min(start==0?24:128,data.count(word.key())-start);
        TaskUi.recommendationWorker.execute(()->{
            try{
                if(ticket!=generation)return;
                if(start==0&&!data.sameSelection(SelectionStore.read(session.store.library.context(),token)))
                    throw new IOException("选区已变化");
                var page=data.samples(word.key(),start,amount,()->ticket!=generation);
                if(page.size()!=amount)throw new IllegalStateException("样图范围已变化");
                List<Models.MediaItem> items=new ArrayList<>(page.size());
                Map<Long,Integer> scores=new HashMap<>();
                for(var sample:page){
                    items.add(sample.item());
                    scores.put(sample.item().id,sample.score());
                }
                session.main.post(()->{
                    if(ticket!=generation||samples==null)return;
                    if(result()!=data){fail("样图范围已变化");return;}
                    offset+=items.size();
                    samples.append(items,scores,offset<data.count(word.key()));
                });
            }catch(Exception e){
                session.main.post(()->{if(ticket==generation)fail("样图范围已变化，请重新查看");});
            }
        });
    }
}
