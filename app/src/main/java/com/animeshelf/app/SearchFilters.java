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
    final boolean display;
    private final Map<String,SearchSection> rows=new LinkedHashMap<>();
    private final SearchEditors editors;
    private String expanded;
    private boolean more;
    private int layoutVersion;

    private void add(LinearLayout parent,String key,String glyph){
        var row=new SearchSection(ui,parent,key,glyph,ui.title(key),"advanced".equals(key),()->toggle(key));
        rows.put(key,row);
        if(FIELDS.equals(key)){
            row.title.setPaddingRelative(row.title.getPaddingStart(),row.title.getPaddingTop(),0,row.title.getPaddingBottom());
            row.bar.addView(ContextHelp.tip(host,ui.title(key),draft.spec.legacy
                    ?"长按只选该字段，再次长按恢复常规字段。切换新版后可查模型特征。"
                    :"可多选。长按只选一项，再长按恢复常规字段。模型特征查已有识别结果的原文和中文译名，无需先打标。"),2);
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
        display=DISPLAY.equals(target)||state!=null&&state.getBoolean("displayOnly");
        if("Rating".equals(target)||state==null&&target==null)target=COMMON;
        editors=new SearchEditors(this,state);
        sheet=new Dialog(host);
        sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root=TagUi.column(host);
        root.setTag("filterCard");
        root.setBackground(ui.shape(display?GalleryTone.of(host).card:ui.bg,12,0));
        root.setPadding(0,ui.dp(8),0,ui.dp(14));
        root.setClickable(true);
        // Anchor to the available viewport, independently of the expanded section.
        FrameLayout viewport=new FrameLayout(host){
            private int cardTop,occluded;
            private final android.graphics.Rect visible=new android.graphics.Rect();
            private final int[] position=new int[2];
            { getViewTreeObserver().addOnGlobalLayoutListener(this::updateVisibleArea); }
            void updateVisibleArea(){
                // Floating windows can retain their full height even under ADJUST_RESIZE.
                getWindowVisibleDisplayFrame(visible);
                getLocationOnScreen(position);
                int hidden=Math.max(0,position[1]+getHeight()-visible.bottom);
                if(hidden!=occluded&&hidden<getHeight()){
                    occluded=hidden;requestLayout();
                }
            }
            @Override protected void onMeasure(int width,int height){
                int w=MeasureSpec.getSize(width),full=MeasureSpec.getSize(height);
                int h=full>occluded?full-occluded:full;
                int margin=ui.dp(ui.narrow?12:16);
                int cardWidth=Math.min(ui.dp(640),Math.max(0,w-2*margin));
                int limit=Math.round(h*(h<ui.dp(400)?.94f:.78f));
                root.measure(MeasureSpec.makeMeasureSpec(cardWidth,MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(limit,display?MeasureSpec.AT_MOST:MeasureSpec.EXACTLY));
                cardTop=(h-root.getMeasuredHeight())/2;
                setMeasuredDimension(w,full);
            }
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                int left=(getWidth()-root.getMeasuredWidth())/2;
                root.layout(left,cardTop,left+root.getMeasuredWidth(),cardTop+root.getMeasuredHeight());
            }
        };
        viewport.addView(root);
        viewport.setOnClickListener(v->sheet.cancel());
        LinearLayout top=ui.row();top.setPadding(ui.dp(19),0,ui.dp(10),0);root.addView(top);
        TextView heading=ui.text(ui.str(display?R.string.sf_display:R.string.live_search_filter),18,ui.ink,true);
        heading.setTag("panelTitle");
        var headingBox=new FrameLayout(host);
        top.addView(headingBox,Ui.lp(0,-2,1));
        if(display)headingBox.addView(heading);
        else headingBox.addView(ContextHelp.beside(heading,ContextHelp.tip(host,"搜索筛选",
                "同一类的多个选项命中一个即可，不同类别需要同时满足。堆叠状态单选。点「应用筛选」才生效，取消会放弃本次调整。")));
        Button reset=ui.action(top,ui.str(R.string.live_search_reset),this::reset);
        reset.setTag("reset");reset.setTextColor(ui.accent);ui.line(root,0);
        scroll=new ScrollView(host);scroll.setVerticalScrollBarEnabled(false);
        scroll.addOnLayoutChangeListener((v,l,t,right,b,ol,ot,or,ob)->{
            if(b-t>=ob-ot||expanded==null||!(scroll.findFocus() instanceof EditText edit))return;
            SearchSection current=rows.get(expanded);
            if(current!=null)scroll.post(()->{
                if(edit.hasFocus()&&edit.isAttachedToWindow()){
                    int start=SearchSection.top(scroll,current.bar);
                    scroll.scrollTo(0,Math.max(start,SearchSection.top(scroll,edit)+edit.getHeight()+ui.dp(12)-scroll.getHeight()));
                }
            });
        });
        body=TagUi.column(host);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(display)body.setPadding(ui.side,0,ui.side,ui.dp(12));
        else{
            add(body,COMMON,"filter");add(body,SCOPE,"folder");add(body,FIELDS,"fields");
            add(body,"advanced","settings");
        }
        advanced=TagUi.column(host);body.addView(advanced);
        String[] icons={"calendar","disk","dimensions","file","tag"};
        if(!display)for(int i=0;i<icons.length;i++)add(advanced,ADVANCED.get(i),icons[i]);
        ui.line(root,0);
        SearchWrap bottom=ui.footer();
        root.addView(bottom);
        Button cancel=ui.footerAction(bottom,ui.str(R.string.live_search_cancel),false,sheet::dismiss);
        cancel.setTag("cancel");
        apply=ui.footerAction(bottom,"",true,()->{
            if(!draft.valid())return;
            normalize(draft.spec);
            boolean changed=!draft.same(committed);
            sheet.dismiss();
            if(changed)host.apply(draft.spec);
        });
        apply.setTag("apply");
        sheet.setContentView(viewport);sheet.setCanceledOnTouchOutside(true);
        Window w=sheet.getWindow();w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.CENTER);w.setDimAmount(.36f);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        sheet.setOnDismissListener(dialog->{
            editors.cancel();
            if(host.panel==this)host.panel=null;
        });
        more=state==null?draft.advanced()>0:state.getBoolean("more");
        if(target!=null&&ADVANCED.contains(target))more=true;
        refresh();sheet.show();
        w.setLayout(-1,-1);
        if(display)editors.open(body,DISPLAY);
        else if(target!=null)toggle(target);
        if(state!=null)scroll.post(()->scroll.scrollTo(0,state.getInt("scroll")));
    }

    void save(Bundle state){
        state.putBoolean("displayOnly",display);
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
        rows.get(expanded).collapse();
        expanded=null;
    }
    private void reset(){
        ++layoutVersion;
        if(display){
            SearchSpec defaults=new SearchSpec();draft.spec.sort=defaults.sort;draft.spec.grouping=defaults.grouping;
            draft.spec.namePrefixChars=defaults.namePrefixChars;
            draft.spec.ascending=defaults.ascending;draft.spec.fold=defaults.fold;editors.resetDisplay();return;
        }
        collapse();draft.reset();more=false;editors.reset();refresh();
    }
    private void toggle(String key){
        SearchSection header=rows.get(key);
        int before=header.offset(scroll);
        boolean initial=!header.bar.isLaidOut();
        body.setPadding(0,0,0,0);
        boolean closing=key.equals(expanded);
        collapse();
        if("advanced".equals(key))more=!more;
        else if(!closing){
            expanded=key;
            LinearLayout box=TagUi.column(host);
            boolean detail=ADVANCED.contains(key);
            int x=ui.dp(ui.narrow?7:12);
            if(detail){box.setBackground(ui.shape(ui.tone,6,0));box.setPadding(x,ui.dp(9),x,ui.dp(6));}
            var lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(ui.side,ui.dp(6),ui.side,ui.dp(10));
            header.root.addView(box,lp);editors.open(box,key);
        }
        refresh();
        int version=++layoutVersion;
        header.reveal(scroll,before,()->version==layoutVersion&&sheet.isShowing(),(y,height,visible,wanted)->{
            boolean direct=initial&&expanded!=null&&ADVANCED.contains(expanded);
            if(!direct&&(!FIELDS.equals(expanded)||y<=wanted))return -1;
            // Snap to a complete row while keeping the newly opened editor in view.
            int limit=Math.max(0,body.getHeight()-height);
            int minimum=direct?limit:y-wanted;
            int desired=y;
            for(SearchSection row:rows.values()){
                int rowTop=SearchSection.top(scroll,row.bar);
                if(rowTop>=minimum&&rowTop<desired)desired=rowTop;
            }
            if(limit>0&&key.equals("Date")&&height-visible>=ui.dp(47))
                desired=SearchSection.top(scroll,rows.get("advanced").bar);
            return desired;
        });
    }
    void refresh(){
        Set<String> items=items(draft.spec);
        int count=items.size(),advancedCount=draft.advanced();
        advanced.setVisibility(more?View.VISIBLE:View.GONE);
        for(var pair:rows.entrySet()){
            String key=pair.getKey();SearchSection h=pair.getValue();
            boolean open=key.equals("advanced")?more:key.equals(expanded);
            String label;
            if(key.equals("advanced"))label=advancedCount==0?"":host.getString(R.string.sf_set,ui.number(advancedCount));
            else if(ADVANCED.contains(key))label=ui.label(draft,key);
            else if(key.equals(FIELDS))label=items.contains(FIELDS)?editors.fieldSummary():draft.spec.fieldLabel();
            else{
                StringJoiner join=new StringJoiner(" · ");
                if(key.equals(COMMON)){
                    for(String item:List.of("favorite","untagged","pending","type","orientation","rating","stack"))
                        if(items.contains(item))join.add(ui.label(draft,item));
                }else for(String item:items)if(group(item).equals(key))join.add(ui.label(draft,item));
                label=open&&key.equals(COMMON)&&join.length()>0
                        ?host.getString(R.string.sf_set,ui.number((int)items.stream().filter(k->group(k).equals(COMMON)).count()))
                        :join.toString();
            }
            boolean bad=!draft.valid(key);
            if(bad)label=COMMON.equals(key)?"至少选择一项":ui.str(key.equals(FIELDS)?R.string.sf_required:key.equals(SCOPE)?R.string.sf_conflict:R.string.sf_error);
            boolean band=key.equals("advanced");
            boolean chosen=key.equals(FIELDS)?items.contains(FIELDS):!label.isEmpty()&&!band;
            if(key.equals(SCOPE)&&label.isEmpty())label=ui.str(R.string.sv_library);
            if(label.isEmpty())label=ui.str(R.string.sf_any);
            h.bind(label,null,chosen,open,bad,null);
        }
        boolean valid=draft.valid();
        apply.setEnabled(valid);
        String caption=display?ui.str(R.string.sf_confirm):ui.str(R.string.live_search_apply)+(count>0?" · "+count:"");
        if(!caption.contentEquals(apply.getText()))apply.setText(caption);
    }
}
