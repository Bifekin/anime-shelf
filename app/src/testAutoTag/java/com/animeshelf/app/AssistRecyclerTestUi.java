package com.animeshelf.app;

import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.IdentityHashMap;
import java.util.Map;

/** Test access to RecyclerView bindings, including entries outside the visible viewport. */
final class AssistRecyclerTestUi {
    static Rows recommendationRows(View root){
        RecyclerView view=find(root,AssistRecommendationAdapter.class);
        if(view==null)throw new AssertionError("Missing recommendation list");
        return new Rows(view);
    }

    static Grid reviewGrid(View root){
        RecyclerView view=find(root,AssistThumbnailAdapter.class);
        if(view==null)throw new AssertionError("Missing review grid");
        return new Grid(view);
    }

    private static RecyclerView find(View root,Class<?> adapter){
        if(root instanceof RecyclerView view&&adapter.isInstance(view.getAdapter()))return view;
        if(root instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                RecyclerView found=find(group.getChildAt(i),adapter);
                if(found!=null)return found;
            }
        }
        return null;
    }

    static final class Rows {
        final RecyclerView view;
        final AssistRecommendationAdapter adapter;
        final LinearLayoutManager layout;
        private final Map<View,BoundRow> holders=new IdentityHashMap<>();

        Rows(RecyclerView view){
            this.view=view;
            adapter=(AssistRecommendationAdapter)view.getAdapter();
            layout=(LinearLayoutManager)view.getLayoutManager();
        }
        int count(){return adapter.getItemCount();}
        String textAt(int position){return position==0?"":adapter.lines().get(position-1).text();}
        boolean tap(int position){return adapter.activate(position,false);}
        int first(){return layout.findFirstVisibleItemPosition();}
        void scroll(int distance){view.scrollBy(0,distance);}
        void jump(int position,int offset){layout.scrollToPositionWithOffset(position,offset);}
        View visible(int position){return layout.findViewByPosition(position);}
        View bind(int position,View recycled){
            int type=adapter.getItemViewType(position);
            BoundRow old=holders.get(recycled);
            AssistRecommendationAdapter.Holder holder=old!=null&&old.type()==type
                    ?old.holder():adapter.onCreateViewHolder(view,type);
            holders.put(holder.itemView,new BoundRow(type,holder));
            adapter.onBindViewHolder(holder,position);
            return holder.itemView;
        }
        private record BoundRow(int type,AssistRecommendationAdapter.Holder holder){}
    }

    static final class Grid {
        final RecyclerView view;
        final AssistThumbnailAdapter adapter;

        Grid(RecyclerView view){this.view=view;adapter=(AssistThumbnailAdapter)view.getAdapter();}
        int count(){return adapter.getItemCount();}
        long idAt(int position){return adapter.getItemId(position);}
        boolean tap(int position){return adapter.activate(position,false);}
        boolean hold(int position){return adapter.activate(position,true);}
        View bind(int position){
            AssistThumbnailAdapter.Tile tile=adapter.onCreateViewHolder(view,0);
            adapter.onBindViewHolder(tile,position);
            return tile.itemView;
        }
    }

    private AssistRecyclerTestUi(){}
}
