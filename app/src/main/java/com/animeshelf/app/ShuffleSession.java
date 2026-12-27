package com.animeshelf.app;

import android.content.Context;
import android.os.CancellationSignal;
import java.util.Random;

/** Process-local; the foreground page alone publishes rounds. No view, activity or bitmap. */
final class ShuffleSession {
    record Options(boolean favorites,int rating,boolean independent) {}
    record Round(ShuffleSource source,ShuffleOrder order,Options options) {
        int size(){ return order==null?0:order.size(); }

        Round draw(Options next,ShuffleHistory.Recent recent,CancellationSignal stop){
            var reader=source.fork();
            var data=reader.read(next.favorites,next.rating,stop);
            var sequence=new ShuffleOrder(data.ids(),data.stacks(),next.independent,new Random(),
                    recent.ids(),recent.stacks(),stop::throwIfCanceled);
            sequence.indexPositions(stop::throwIfCanceled);
            return new Round(reader,sequence,next);
        }

        Round intersect(int focus,CancellationSignal stop){
            var reader=source.fork();
            var data=reader.read(options.favorites,options.rating,stop);
            if(order.survives(data,stop::throwIfCanceled))return new Round(reader,order,options);
            var sequence=order.reconcile(data.ids(),data.stacks(),focus,stop::throwIfCanceled);
            sequence.indexPositions(stop::throwIfCanceled);
            return new Round(reader,sequence,options);
        }
    }

    final long generation;
    final String label;
    volatile ShuffleSettings.Store settings;
    private ShuffleRoundStore.Position cursor=ShuffleRoundStore.Position.TOP;

    void remember(ShuffleGridWindow.Anchor anchor,ShuffleGridWindow.Expansion expansion,
                  ShuffleGridWindow.Anchor parent){
        if(settings==null||round.order()==null)return;
        cursor=new ShuffleRoundStore.Position(anchor,expansion,parent);
        settings.remember(round,cursor,-1,0);
    }

    String scopeLabel(){
        var details=round.source.names().summary();
        return details.isEmpty()?label:label+" · "+details;
    }
    Round round;
    long number;
    int viewed=-1;
    long viewedMember;
    final java.util.Set<Long> dirty=new java.util.HashSet<>();

    ShuffleSession(Context context,LibraryQuery query,String label){
        this.label=label;
        generation=ShuffleHistory.generation(context);
        var source=new ShuffleSource(context,query);
        round=new Round(source,null,new Options(source.favoritesOnly(),0,source.stackOnly()));
    }

    boolean current(Context context){
        return generation==ShuffleHistory.generation(context) && round.source.current();
    }

    // Decoding a page may fail after navigation has begun. Only the visible frame
    // advances the return anchor and hands a replacement round back to the grid.
    void displayed(ShuffleSource source,ShuffleOrder order,Options options,int at,long id,boolean replaced){
        if(replaced)number++;
        boolean moved=replaced||viewed>=0||round.order()!=order;
        round=new Round(source.window(),order,options);
        viewed=at;
        viewedMember=id;
        if(settings!=null){
            if(moved)cursor=cursor.view(order,at,id,replaced);
            settings.remember(round,cursor,at,id);
        }
    }
}
