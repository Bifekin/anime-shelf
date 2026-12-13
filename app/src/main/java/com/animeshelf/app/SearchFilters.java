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
        final ImageView arrow,icon;
        final TextView title,value;
        Header(LinearLayout parent,String key,String glyph){
            boolean band=key.equals("advanced");
            root=TagUi.column(host);parent.addView(root);
            bar=ui.row();bar.setTag("row:"+key);bar.setMinimumHeight(ui.dp(band?41:46));root.addView(bar);
            bar.setPadding(ui.side,0,ui.side,0);
            if(band)bar.setBackgroundColor(ui.tone);
            icon=ui.glyph(glyph,ui.muted,17,17);
            if(!band)bar.addView(icon);
            title=ui.text(ui.title(key),band?14:14.5f,ui.ink,band);
            title.setPadding(band?0:ui.dp(9),ui.dp(6),ui.dp(8),ui.dp(6));
            title.setMaxWidth(host.getResources().getDisplayMetrics().widthPixels*2/5);
            bar.addView(title);
            value=ui.text("",band?12:ui.narrow?12:13,ui.muted,false);
            value.setPadding(0,ui.dp(7),ui.dp(8),ui.dp(7));value.setGravity(band?Gravity.START:Gravity.END);
            bar.addView(value,new LinearLayout.LayoutParams(0,-2,1));
            arrow=ui.glyph("chevron",ui.muted,16,16);bar.addView(arrow);
            if(!band)ui.line(root,0);else root.addView(new View(host),new LinearLayout.LayoutParams(-1,0));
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
        LinearLayout root=TagUi.column(host);
        root.setTag("filterCard");
        root.setBackground(ui.shape(ui.bg,24,0));
        root.setPadding(0,ui.dp(8),0,ui.dp(14));
        root.setClickable(true);
        // Center once. Growing editors consume the space below the card before scrolling.
        // A short viewport (IME or landscape) can temporarily lift it without losing its anchor.
        FrameLayout viewport=new FrameLayout(host){
            private int anchor=-1,initialHeight,cardTop,occluded;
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
                int edge=Math.min(ui.dp(20),h/24);
                int limit=h-2*edge;
                if(anchor>=0){
                    cardTop=h>=initialHeight?anchor:Math.max(edge,Math.min(anchor,h-edge-ui.dp(480)));
                    limit=h-edge-cardTop;
                }
                root.measure(MeasureSpec.makeMeasureSpec(cardWidth,MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
                if(anchor<0)cardTop=(h-root.getMeasuredHeight())/2;
                setMeasuredDimension(w,full);
            }
            @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
                if(anchor<0&&getHeight()>0){anchor=cardTop;initialHeight=getHeight();}
                int left=(getWidth()-root.getMeasuredWidth())/2;
                root.layout(left,cardTop,left+root.getMeasuredWidth(),cardTop+root.getMeasuredHeight());
            }
        };
        viewport.addView(root);
        viewport.setOnClickListener(v->sheet.cancel());
        LinearLayout top=ui.row();top.setPadding(ui.dp(19),0,ui.dp(10),0);root.addView(top);
        top.addView(ui.text(ui.str(R.string.live_search_filter),18,ui.ink,true),new LinearLayout.LayoutParams(0,-2,1));
        Button reset=ui.action(top,ui.str(R.string.live_search_reset),this::reset);
        reset.setTag("reset");reset.setTextColor(ui.accent);ui.line(root,0);
        scroll=new ScrollView(host);scroll.setVerticalScrollBarEnabled(false);
        scroll.addOnLayoutChangeListener((v,l,t,right,b,ol,ot,or,ob)->{
            if(b-t>=ob-ot||expanded==null||!(scroll.findFocus() instanceof EditText edit))return;
            Header current=rows.get(expanded);
            if(current!=null)scroll.post(()->{
                if(edit.hasFocus()&&edit.isAttachedToWindow()){
                    int start=top(current.bar);
                    scroll.scrollTo(0,Math.max(start,top(edit)+edit.getHeight()+ui.dp(12)-scroll.getHeight()));
                }
            });
        });
        body=TagUi.column(host);scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        boolean display=DISPLAY.equals(target)||state!=null&&state.getBoolean("displayOnly");
        if(display)new Header(body,DISPLAY,"sort");
        else{
            new Header(body,COMMON,"filter");new Header(body,SCOPE,"folder");new Header(body,FIELDS,"fields");
            new Header(body,"advanced","settings");
        }
        advanced=TagUi.column(host);body.addView(advanced);
        String[] icons={"starOutline","calendar","disk","dimensions","file","tag"};
        if(!display)for(int i=0;i<icons.length;i++)new Header(advanced,ADVANCED.get(i),icons[i]);
        ui.line(root,0);
        LinearLayout bottom=ui.row();bottom.setPadding(ui.side,ui.dp(12),ui.side,0);root.addView(bottom);
        Button cancel=ui.action(bottom,ui.str(R.string.live_search_cancel),sheet::dismiss);
        cancel.setTag("cancel");cancel.setTextSize(15);cancel.setMinimumHeight(ui.dp(48));
        cancel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);ui.surface(cancel,ui.tone,14,0,1);
        var lp=new LinearLayout.LayoutParams(0,-2,1);lp.rightMargin=ui.dp(10);cancel.setLayoutParams(lp);
        apply=ui.action(bottom,"",()->{
            if(!draft.valid())return;
            normalize(draft.spec);
            boolean changed=!draft.same(committed);
            sheet.dismiss();
            if(changed)host.apply(draft.spec);
        });
        apply.setTag("apply");apply.setTextColor(Color.WHITE);
        apply.setTextSize(15);apply.setMinimumHeight(ui.dp(48));apply.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        ui.surface(apply,SearchStyle.BLUE,14,0,1);
        apply.setLayoutParams(new LinearLayout.LayoutParams(0,-2,2));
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
        if(target!=null)toggle(target);
        if(state!=null)scroll.post(()->scroll.scrollTo(0,state.getInt("scroll")));
    }

    void save(Bundle state){
        state.putBoolean("displayOnly",rows.containsKey(DISPLAY));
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
        ++layoutVersion;collapse();
        if(rows.containsKey(DISPLAY)){
            SearchSpec defaults=new SearchSpec();draft.spec.sort=defaults.sort;draft.spec.grouping=defaults.grouping;
            draft.spec.ascending=defaults.ascending;draft.spec.fold=defaults.fold;toggle(DISPLAY);return;
        }
        draft.reset();more=false;editors.reset();refresh();
    }
    private void toggle(String key){
        Header header=rows.get(key);
        int before=top(header.bar)-scroll.getScrollY();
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
            if(detail){box.setBackground(ui.shape(ui.tone,14,0));box.setPadding(x,ui.dp(9),x,ui.dp(6));}
            var lp=new LinearLayout.LayoutParams(-1,-2);lp.setMargins(ui.side,0,ui.side,ui.dp(10));
            header.root.addView(box,lp);editors.open(box,key);
        }
        refresh();
        int version=++layoutVersion;
        body.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                body.getViewTreeObserver().removeOnPreDrawListener(this);
                if(version!=layoutVersion||!sheet.isShowing())return true;
                int y=top(header.bar),height=scroll.getHeight();
                int visible=Math.min(height,header.root.getHeight());
                int wanted=Math.max(0,Math.min(before,height-visible));
                boolean direct=initial&&expanded!=null&&ADVANCED.contains(expanded);
                if(direct||FIELDS.equals(expanded)&&y>wanted){
                    // Snap to a complete row while keeping the newly opened editor in view.
                    int limit=Math.max(0,body.getHeight()-height);
                    int minimum=direct?limit:y-wanted;
                    int desired=y;
                    for(Header row:rows.values()){
                        int rowTop=top(row.bar);
                        if(rowTop>=minimum&&rowTop<desired)desired=rowTop;
                    }
                    if(limit>0&&key.equals("Rating")&&height-visible>=ui.dp(41))
                        desired=top(rows.get("advanced").bar);
                    if(limit>0&&key.equals("Date")&&height-visible>=ui.dp(47))
                        desired=top(rows.get("Rating").bar);
                    if(desired>limit){
                        int target=desired;
                        body.setPadding(0,0,0,target-limit);
                        body.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
                            public boolean onPreDraw(){
                                body.getViewTreeObserver().removeOnPreDrawListener(this);
                                if(version==layoutVersion)scroll.scrollTo(0,target);
                                return true;
                            }
                        });
                        return false;
                    }
                    wanted=y-desired;
                }
                scroll.scrollTo(0,Math.max(0,y-wanted));return true;
            }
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
                if(key.equals(COMMON)){
                    for(String item:List.of("favorite","untagged","pending","type","orientation","rating","stack"))
                        if(items.contains(item))join.add(ui.label(draft,item));
                }else for(String item:items)if(group(item).equals(key))join.add(ui.label(draft,item));
                label=join.toString();
            }
            boolean bad=!draft.valid(key);
            if(bad)label=ui.str(key.equals(FIELDS)?R.string.sf_required:key.equals(SCOPE)?R.string.sf_conflict:R.string.sf_error);
            boolean band=key.equals("advanced");
            boolean chosen=key.equals(FIELDS)?items.contains(FIELDS):!label.isEmpty()&&!band;
            if(key.equals(SCOPE)&&label.isEmpty())label=ui.str(R.string.sv_library);
            h.icon.setColorFilter(chosen?ui.accent:ui.muted);
            h.title.setTypeface(open||band?android.graphics.Typeface.DEFAULT_BOLD:android.graphics.Typeface.DEFAULT);
            h.value.setTypeface(chosen?android.graphics.Typeface.DEFAULT_BOLD:android.graphics.Typeface.DEFAULT);
            h.value.setTextColor(bad?0xffd9473b:chosen||band?ui.accent:ui.muted);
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
