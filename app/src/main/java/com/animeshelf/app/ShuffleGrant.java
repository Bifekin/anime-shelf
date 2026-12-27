package com.animeshelf.app;

import android.app.Activity;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import java.util.*;

/**
 * One immutable set of explicitly approved IDs. The batch contains its original source,
 * membership and identities, never a view, menu, or permission to expand the selection.
 * Passed through the same handlers as a normal list; recheck it at the worker boundary.
 */
public final class ShuffleGrant extends AbstractList<Long> implements RandomAccess {
    private static final String EXTRA="shuffleOperation";
    private static final Map<String,ShuffleGrant> launches=new HashMap<>();
    private final ShuffleSelection.Batch batch;
    long menuGeneration,menuSerial;
    ShuffleSelection.Batch batch(){return batch;}

    ShuffleGrant(ShuffleSelection.Batch batch){this.batch=batch;}
    @Override public Long get(int index){return batch.ids.get(index);}
    @Override public int size(){return batch.ids.size();}
    long stack(long id){return batch.items.get(id).stack();}
    boolean current(Context context){return batch.current(context);}
    boolean allows(Models.MediaItem item){
        return item!=null&&!item.hidden&&!item.offline&&!item.video
                &&ShuffleSelection.Identity.of(item).equals(batch.items.get(item.id));
    }
    long totalBytes(){
        long bytes=0;
        for(var identity:batch.items.values())bytes+=identity.bytes();
        return bytes;
    }

    public static void require(Context c,List<Long> ids){
        if(ids instanceof ShuffleGrant grant)grant.verify(c);
    }

    public void verify(Context context){batch.require(context,batch.ids);}

    // A selected representative may be a strict subset of a stack. Do not let an
    // implicit merge, dissolution or file operation pull unconfirmed members along.
    void requireCompleteStacks(Context context){
        Map<Long,Integer> counts=new LinkedHashMap<>();
        for(long id:this){
            long key=stack(id);
            if(key>0)counts.merge(key,1,Integer::sum);
        }
        if(counts.isEmpty())return;
        var db=AppDatabase.get(context).getReadableDatabase();
        var keys=new ArrayList<>(counts.keySet());
        for(int i=0;i<keys.size();i+=StackRepository.PAGE){
            var part=keys.subList(i,Math.min(keys.size(),i+StackRepository.PAGE));
            try(var cursor=db.rawQuery("SELECT stack_id,COUNT(*) FROM media_stack_items WHERE stack_id IN ("
                    +StackRepository.marks(part.size())+") GROUP BY stack_id",StackRepository.args(part))){
                if(cursor.getCount()!=part.size())throw ShuffleSelection.Batch.changed();
                while(cursor.moveToNext())if(counts.get(cursor.getLong(0))!=cursor.getInt(1))
                    throw incomplete();
            }
        }
    }

    StackSelection.Targets cards(Context c,long expanded){
        var members=new ArrayList<Long>();
        var cards=new LinkedHashMap<Long,StackSelection.Card>();
        var seen=new HashSet<Long>();
        for(long id:this){
            long stack=stack(id);
            if(stack<=0||stack==expanded)continue;
            int position=batch.round.order().position(id);
            int count=position<0?0:batch.round.order().memberCount(position);
            if(count<2)continue;
            members.add(id);
            if(seen.add(stack))cards.put(id,new StackSelection.Card(stack,count));
        }
        if(cards.isEmpty())throw incomplete();
        new ShuffleGrant(batch.narrow(members)).requireCompleteStacks(c);
        return new StackSelection.Targets(new ArrayList<>(cards.keySet()),cards,members.size());
    }

    static IllegalStateException incomplete(){
        return new IllegalStateException("此操作会影响未选的堆叠成员。请选齐整叠，或回普通图库处理");
    }

    /** Pass only a one-use ticket to the next activity. Rotation retains it, process death revokes it. */
    public static Intent attach(Intent intent,List<Long> ids){
        if(ids instanceof ShuffleGrant grant){
            String token=UUID.randomUUID().toString();
            launches.put(token,grant);
            new Handler(Looper.getMainLooper()).postDelayed(()->launches.remove(token),30_000);
            intent.putExtra(EXTRA,token);
        }
        return intent;
    }

    public static final class Handoff extends Fragment {
        private ShuffleGrant grant;
        public Handoff(){}
    }

    public static ShuffleGrant claim(Activity activity){
        var intent=activity.getIntent();
        if(!intent.hasExtra(EXTRA))return null;
        var manager=activity.getFragmentManager();
        var state=(Handoff)manager.findFragmentByTag(EXTRA);
        if(state==null){
            state=new Handoff();
            state.grant=launches.remove(intent.getStringExtra(EXTRA));
            state.setRetainInstance(true);
            manager.beginTransaction().add(state,EXTRA).commitNow();
        }
        if(state.grant==null||!state.grant.current(activity))throw ShuffleSelection.Batch.changed();
        return state.grant;
    }
}
