package com.animeshelf.app;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.*;
import static com.animeshelf.app.SearchDraft.*;

final class SearchFilters {
    final GlobalSearchActivity host;
    final SearchDraft draft;
    final Dialog sheet;
    final SearchStyle ui;
    private final ScrollView scroll;
    private final LinearLayout body,advanced;
    private final Button apply;
    private final Map<String,Header> rows=new LinkedHashMap<>();
    private final SearchEditors editors;
    private String expanded;
    private boolean more;
    private int layoutVersion;

    private final class Header {
        final LinearLayout root,bar;
        final ImageView arrow;
        final TextView value;
        Header(LinearLayout parent,String key,String glyph){
            root=TagUi.column(host);parent.addView(root);
            bar=ui.row();bar.setTag("row:"+key);bar.setMinimumHeight(ui.dp(56));root.addView(bar);
            bar.setPadding(ui.dp(4),ui.dp(4),0,ui.dp(4));
            bar.addView(ui.glyph(glyph,ui.accent));
            TextView title=Ui.title(host,ui.title(key),15);
            bar.addView(title,new LinearLayout.LayoutParams(0,-2,1));
            value=Ui.muted(host,"");value.setTextSize(14);value.setGravity(Gravity.END);
            bar.addView(value,new LinearLayout.LayoutParams(0,-2,1.35f));
            arrow=ui.glyph("down",ui.muted);bar.addView(arrow);
            View line=new View(host);line.setBackgroundColor(host.getColor(R.color.line));root.addView(line,new LinearLayout.LayoutParams(-1,1));
            bar.setOnClickListener(v->toggle(key));
            rows.put(key,this);
        }
    }

    SearchFilters(GlobalSearchActivity host,SearchSpec committed,String target,Bundle state){
        this.host=host;ui=new SearchStyle(host);
        draft=new SearchDraft(state==null?committed:SearchSpec.parse(state.getString("draft")));
        if(state!=null){
            Bundle pending=state.getBundle("pending");
            if(pending!=null)for(String key:pending.keySet())draft.pending.put(key,pending.getString(key));
            target=state.getString("expanded");
        }
        editors=new SearchEditors(this,state);
        sheet=new Dialog(host);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root=new LinearLayout(host){
            @Override protected void onMeasure(int width,int height){
                int available=MeasureSpec.getSize(height);
                if(available==0)available=getResources().getDisplayMetrics().heightPixels;
                super.onMeasure(width,MeasureSpec.makeMeasureSpec((int)(available*.86f),MeasureSpec.AT_MOST));
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(Ui.roundRect(host.getColor(R.color.dialog_panel),ui.dp(20)));
        root.setPadding(ui.dp(10),ui.dp(4),ui.dp(10),ui.dp(6));
        LinearLayout top=ui.row();root.addView(top);
        TextView title=Ui.title(host,ui.str(R.string.live_search_filter),19);
        title.setPadding(ui.dp(12),0,0,0);
        top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ui.action(top,ui.str(R.string.live_search_reset),this::reset).setTag("reset");
        scroll=new ScrollView(host);body=TagUi.column(host);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        new Header(body,COMMON,"filter");new Header(body,SCOPE,"folder");new Header(body,FIELDS,"search");
        new Header(body,"advanced","settings");
        advanced=TagUi.column(host);body.addView(advanced);
        String[] icons={"starOutline","restore","fileTasks","photos","edit","tag"};
        for(int i=0;i<icons.length;i++)new Header(advanced,ADVANCED.get(i),icons[i]);
        new Header(body,DISPLAY,"sort");
        LinearLayout bottom=ui.row();root.addView(bottom);
        Button cancel=ui.action(bottom,ui.str(R.string.live_search_cancel),sheet::dismiss);
        cancel.setTag("cancel");cancel.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        apply=ui.action(bottom,"",()->{
            if(!draft.valid())return;
            normalize(draft.spec);
            boolean changed=!draft.same(committed);
            sheet.dismiss();
            if(changed)host.apply(draft.spec);
        });
        apply.setTag("apply");apply.setTextColor(Color.WHITE);
        apply.setBackground(Ui.roundRect(SearchStyle.BLUE,ui.dp(16)));
        apply.setLayoutParams(new LinearLayout.LayoutParams(0,-2,2));
        sheet.setContentView(root);sheet.setCanceledOnTouchOutside(true);
        Window w=sheet.getWindow();w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.setOnDismissListener(dialog->{
            editors.cancel();
            if(host.panel==this)host.panel=null;
        });
        more=state==null?draft.advanced()>0:state.getBoolean("more");
        if(target!=null&&ADVANCED.contains(target))more=true;
        refresh();sheet.show();w.setLayout(-1,-2);
        if(target!=null)toggle(target);
        if(state!=null)scroll.post(()->scroll.scrollTo(0,state.getInt("scroll")));
    }

    void save(Bundle state){
        state.putString("draft",draft.spec.json());state.putString("expanded",expanded);
        state.putBoolean("more",more);state.putInt("scroll",scroll.getScrollY());
        Bundle pending=new Bundle();draft.pending.forEach(pending::putString);
        state.putBundle("pending",pending);editors.save(state);
    }
    void stopLookup(){editors.stopLookup();}
    void originsChanged(){editors.originsChanged();}
    void dismiss(){editors.cancel();sheet.dismiss();}
    private void collapse(){
        editors.cancel();
        if(expanded==null)return;
        LinearLayout root=rows.get(expanded).root;
        if(root.getChildCount()>2)root.removeViewAt(2);
        expanded=null;
    }
    private void reset(){
        ++layoutVersion;collapse();draft.reset();more=false;editors.reset();refresh();
    }
    private void toggle(String key){
        Header header=rows.get(key);
        int before=top(header.bar)-scroll.getScrollY();
        boolean closing=key.equals(expanded);
        collapse();
        if("advanced".equals(key))more=!more;
        else if(!closing){
            expanded=key;
            LinearLayout box=TagUi.column(host);box.setPadding(ui.dp(8),0,ui.dp(8),ui.dp(8));
            header.root.addView(box);editors.open(box,key);
        }
        refresh();
        int version=++layoutVersion;
        scroll.post(()->{
            if(version!=layoutVersion||!sheet.isShowing())return;
            int y=top(header.bar);
            int wanted=Math.max(0,Math.min(before,scroll.getHeight()-Math.min(header.root.getHeight(),ui.dp(164))));
            scroll.scrollTo(0,Math.max(0,y-wanted));
        });
    }
    private int top(View v){
        int y=0;
        while(v!=scroll){y+=v.getTop();v=(View)v.getParent();}
        return y;
    }
    void refresh(){
        Set<String> items=items(draft.spec);
        int count=items.size(),advancedCount=draft.advanced();
        advanced.setVisibility(more?View.VISIBLE:View.GONE);
        for(var pair:rows.entrySet()){
            String key=pair.getKey();Header h=pair.getValue();
            boolean open=key.equals("advanced")?more:key.equals(expanded);
            String label;
            if(key.equals("advanced"))label=advancedCount==0?"":host.getString(R.string.sf_set,ui.number(advancedCount));
            else if(key.equals(DISPLAY))label=editors.displaySummary();
            else if(ADVANCED.contains(key))label=ui.label(draft,key);
            else if(key.equals(FIELDS))label=items.contains(FIELDS)?editors.fieldSummary():ui.str(R.string.sf_all);
            else{
                StringJoiner join=new StringJoiner(" · ");
                for(String item:items)if(group(item).equals(key))join.add(ui.label(draft,item));
                label=join.toString();
            }
            boolean bad=!draft.valid(key);
            if(bad)label=ui.str(key.equals(FIELDS)?R.string.sf_required:key.equals(SCOPE)?R.string.sf_conflict:R.string.sf_error);
            h.value.setTextColor(bad?0xffeb655e:label.isEmpty()?ui.muted:ui.accent);
            if(label.isEmpty())label=ui.str(R.string.sf_any);
            if(!label.contentEquals(h.value.getText()))h.value.setText(label);
            h.arrow.setRotation(open?180:0);
            h.bar.setContentDescription(ui.title(key)+" · "+label+" · "+ui.str(open?R.string.sf_expanded:R.string.sf_collapsed));
        }
        boolean valid=draft.valid();
        apply.setEnabled(valid);apply.setAlpha(valid?1f:.45f);
        String caption=ui.str(R.string.live_search_apply)+(count>0?" · "+count:"");
        if(!caption.contentEquals(apply.getText()))apply.setText(caption);
    }
}
