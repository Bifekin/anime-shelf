package com.animeshelf.app;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.*;
import android.widget.*;
import java.util.*;
import com.animeshelf.app.MappingIndex.Group;
import com.animeshelf.app.MappingIndex.Word;
import com.animeshelf.app.MappingStore.Target;
import static android.view.ViewGroup.LayoutParams.*;

final class MappingRows extends BaseAdapter {
    final AssistMappingActivity a;
    final SearchStyle ui;
    private final int selectedBackground;
    private List<Group> groups=List.of();
    private List<Word> words=List.of();
    MappingHits hits;
    private boolean grouped;
    private int foldedCount;
    private String term="";

    MappingRows(AssistMappingActivity activity){
        a=activity;ui=a.ui;
        GalleryPalette palette=GalleryPalette.of(a);
        selectedBackground=palette.classic&&palette.tone.original?a.getColor(R.color.nav_pill_active):ui.tint;
    }

    void replace(List<Group> next,List<Word> flat,MappingHits evidence){
        hits=evidence;
        groups=next;
        words=flat;
        grouped=a.page().groups;
        foldedCount=0;
        var folded=a.page().folded;
        if(!folded.isEmpty())for(Group g:groups)if(folded.contains(g.tag().id()))foldedCount++;
        term=a.page().text.trim().toLowerCase(Locale.ROOT).replace('_',' ');
        notifyDataSetChanged();
    }

    boolean allFolded(){return !groups.isEmpty()&&foldedCount==groups.size();}

    void setAllFolded(boolean collapse){
        var folded=a.page().folded;
        for(Group group:groups){
            if(collapse)folded.add(group.tag().id());
            else folded.remove(group.tag().id());
        }
        foldedCount=collapse?groups.size():0;
        notifyDataSetChanged();
    }

    @Override public int getCount(){return grouped?groups.size():words.size();}
    @Override public Object getItem(int i){return grouped?groups.get(i):words.get(i);}
    @Override public long getItemId(int i){return grouped?groups.get(i).tag().id():i;}
    @Override public int getViewTypeCount(){return 2;}
    @Override public int getItemViewType(int i){return grouped?0:1;}

    @Override public View getView(int i,View old,ViewGroup parent){
        if(grouped){
            Section section=old instanceof Section s?s:new Section();
            section.bind(groups.get(i),i);
            return section;
        }
        Entry entry=old instanceof Entry e?e:new Entry();
        entry.bind(words.get(i));
        return entry;
    }

    void selectionChanged(ListView list){
        for(int i=0;i<list.getChildCount();i++){
            View child=list.getChildAt(i);
            if(child instanceof Section s)s.mark();
            else if(child instanceof Entry e)e.mark();
        }
    }

    void translationsChanged(ListView list){
        for(int i=0;i<list.getChildCount();i++){
            View child=list.getChildAt(i);
            if(child instanceof Section s)s.chips.set(s.group);
            else if(child instanceof Entry e)e.bind(e.word);
        }
    }

    private String translation(Word w){
        return a.showTranslations&&!w.translation().equals(w.label())?w.translation():"";
    }

    CharSequence caption(Word word,String prefix,String groupName,boolean highlightMatch){
        String translated=translation(word);
        String name=prefix+word.label();
        CharSequence text=highlightMatch?highlight(name):name;
        var styled=new SpannableStringBuilder(text);
        styled.setSpan(new StyleSpan(Typeface.BOLD),prefix.length(),name.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(translated.isEmpty()||translated.equals(groupName))return styled;
        styled.append("  ");
        int start=styled.length();
        styled.append(highlightMatch?highlight(translated):translated);
        styled.setSpan(new RelativeSizeSpan(.86f),start,styled.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(styled.getSpans(start,styled.length(),ForegroundColorSpan.class).length==0)
            styled.setSpan(new ForegroundColorSpan(ui.muted),start,styled.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    private CharSequence highlight(String label){
        if(term.isEmpty())return label;
        int start=label.toLowerCase(Locale.ROOT).replace('_',' ').indexOf(term);
        if(start<0||start+term.length()>label.length())return label;
        var styled=new SpannableString(label);
        styled.setSpan(new ForegroundColorSpan(ui.accent),start,start+term.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }
    private int dp(int value){return ui.dp(value);}
    private static LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,WRAP_CONTENT,1);}
    private static void truncate(TextView t){
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
    }
    private TextView secondary(String label){
        TextView t=ui.text(label,12,ui.muted,false);
        Ui.themeText(t,Color.TRANSPARENT);
        truncate(t);return t;
    }

    final class Section extends LinearLayout {
        final LinearLayout header=ui.row();
        final TextView title=ui.text("",15,ui.ink,true),amount=secondary("");
        final ImageView caret=new ImageView(a);
        final ImageButton add;
        final Chips chips=new Chips();
        Group group;
        int position;
        Section(){
            super(a);setOrientation(VERTICAL);
            Ui.themeText(title,Color.TRANSPARENT);
            caret.setImageDrawable(new ToolbarIcons.Icon("down",ui.muted));
            header.addView(caret,new LayoutParams(dp(16),dp(16)));
            truncate(title);title.setPadding(dp(6),0,dp(6),0);title.setAccessibilityHeading(true);
            header.addView(title,weight());
            header.addView(amount);
            addView(header,new LayoutParams(MATCH_PARENT,WRAP_CONTENT));
            add=ToolbarIcons.button(a,"add","添加关联",()->{if(a.ready())a.beginAdd(group.tag());});
            add.setImageDrawable(new ToolbarIcons.Icon("add",ui.accent));
            add.setPadding(dp(9),dp(9),dp(9),dp(9));
            header.addView(add,new LayoutParams(dp(38),dp(38)));
            header.setMinimumHeight(dp(38));
            ActionStyle.icon(header);
            header.setOnClickListener(v->{
                if(!a.ready())return;
                if(a.selectionMode()){a.selectGroup(group);return;}
                var folded=a.page().folded;
                if(folded.remove(group.tag().id()))foldedCount--;
                else{folded.add(group.tag().id());foldedCount++;}
                bind(group,position);
                a.updateFoldAction();
            });
            header.setOnLongClickListener(v->{if(a.ready())a.drag.begin(position);return true;});
            header.setFocusable(true);
            addView(chips,new LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        }
        void bind(Group g,int index){
            group=g;position=index;
            boolean folded=a.page().folded.contains(g.tag().id());
            setPadding(ui.side,dp(3),ui.side,dp(folded?3:9));
            title.setText(highlight(g.tag().name()));
            int n=g.words().size();
            amount.setText(n==g.total()?n+" 项":"匹配 "+n+" / "+g.total());
            caret.setRotation(folded?-90f:0);
            header.setContentDescription(g.tag().name()+"，"+amount.getText()+"，"+(folded?"展开":"收起"));
            add.setContentDescription("为"+g.tag().name()+"添加关联");
            add.setTooltipText(add.getContentDescription());
            chips.setVisibility(folded?GONE:VISIBLE);
            chips.set(g);
            mark();
        }
        void mark(){
            add.setVisibility(a.selectionMode()?INVISIBLE:VISIBLE);
            boolean all=a.selectionMode()&&a.selectedGroups.contains(group.tag().id());
            header.setSelected(all);
            title.setTextColor(all?ui.accent:ui.ink);
            chips.update();
        }
    }

    String description(Word w){
        var link=a.session.snapshot.link(w.key());
        String translated=translation(w);
        return w.label()+(w.key().equals(w.label())?"":"，"+w.key())+(translated.isEmpty()?"":"，"+translated)+"，"+
                (link.explicit()!=null?"手动关联到"+link.explicit().name():link.inferred()!=null?"同名匹配到"+link.inferred().name():"未关联");
    }

    final class Entry extends LinearLayout {
        final TextView label=ui.text("",14,ui.ink,true),sub=secondary(""),target=ui.text("",13,ui.accent,false);
        final TextView count=ui.text("",13,ui.accent,true);
        Word word;
        Target linked;
        Entry(){
            super(a);setGravity(Gravity.CENTER_VERTICAL);
            setPadding(ui.side,dp(6),ui.side,dp(6));
            var left=TagUi.column(a);
            truncate(label);truncate(target);
            left.addView(label);left.addView(sub);
            sub.setPadding(0,dp(3),0,0);
            addView(left,new LayoutParams(0,WRAP_CONTENT,1.65f));
            ActionStyle.icon(count);
            Ui.themeText(label,Color.TRANSPARENT);
            Ui.themeText(count,Color.TRANSPARENT);
            Ui.themeText(target,Color.TRANSPARENT);
            count.setMinimumHeight(dp(36));
            count.setMinimumWidth(dp(56));
            count.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            count.setPadding(dp(6),0,dp(6),0);
            count.setOnClickListener(v->{if(a.ready())a.batch.show(word);});
            addView(count);
            target.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            target.setPadding(dp(6),0,0,0);target.setMinimumHeight(dp(36));
            addView(target,weight());
            target.setOnClickListener(v->{
                if(!a.ready())return;
                if(a.selectionMode()||linked==null||a.page().detail!=null)a.click(word);
                else a.details(linked);
            });
            setOnClickListener(v->{if(a.ready())a.click(word);});
            View.OnLongClickListener select=v->{if(a.ready())a.toggle(word);return true;};
            setOnLongClickListener(select);target.setOnLongClickListener(select);
            setFocusable(true);
        }
        void bind(Word w){
            word=w;
            count.setVisibility(hits==null?View.GONE:View.VISIBLE);
            if(hits!=null){
                String amount=hits.count(w.key())+" 张";
                count.setText(amount);
                count.setContentDescription("查看"+w.label()+"的本批样图，命中"+amount);
            }else{
                count.setText("");
                count.setContentDescription(null);
            }
            var snap=a.session.snapshot;
            var link=snap.link(w.key());linked=link.effective();
            label.setText(highlight(w.label()));
            boolean ignored=snap.ignoredFeatures.contains(w.key())||linked!=null&&snap.ignoredTags.contains(linked.id());
            String kind=AssistMappingActivity.TYPES[w.type()];
            String translated=translation(w);
            String caption=kind+(translated.isEmpty()?"":" · "+translated);
            sub.setText(highlight((ignored?"已忽略 · ":"")+caption));
            setContentDescription(description(w)+(ignored?"，已忽略":""));
            mark();
        }
        void mark(){
            boolean selected=a.page().selected.contains(word.key());
            setSelected(selected);
            target.setContentDescription(a.selectionMode()?(selected?"取消选择":"选择")+word.label():
                    linked==null?"关联"+word.label():a.page().detail!=null?"查看"+word.label():"查看"+linked.name()+"的特征");
            setBackgroundColor(selected?selectedBackground:Color.TRANSPARENT);
            label.setTextColor(selected?ui.accent:ui.ink);
            if(selected){
                target.setText("已选");
            }else{
                var link=a.session.snapshot.link(word.key());
                boolean same=link.explicit()!=null&&link.explicit().equals(a.page().adding);
                target.setText(same?"已关联":linked==null?(a.selectionMode()?"未关联":"关联到…"):
                        (link.explicit()==null?"同名 · ":"")+linked.name());
            }
            target.setTextColor(!selected&&a.selectionMode()&&linked==null?ui.muted:ui.accent);
        }
    }

    /** Measure only the first two lines. Very large groups open as a virtualized flat list. */
    final class Chips extends ViewGroup {
        final int gap=dp(6);
        Group group;
        int used;
        final TextView more;
        Chips(){
            super(a);
            more=new TextView(a);
            ActionStyle.secondary(more);
            Ui.themeText(more,Color.TRANSPARENT);
            ActionStyle.compactSize(more,0,30);
            more.setTextSize(12);
            more.setOnClickListener(v->{if(a.ready())a.details(group.tag());});
            addView(more,new LayoutParams(WRAP_CONTENT,WRAP_CONTENT));
        }

        void set(Group g){
            group=g;used=0;
            requestLayout();
        }
        TextView chip(int index,Word w){
            TextView b;
            if(index>=getChildCount()){
                b=new TextView(a);truncate(b);
                b.setFocusable(true);
                b.setOnClickListener(v->{if(a.ready())a.click((Word)v.getTag());});
                b.setOnLongClickListener(v->{if(a.ready())a.toggle((Word)v.getTag());return true;});
                addViewInLayout(b,-1,new LayoutParams(WRAP_CONTENT,WRAP_CONTENT),true);
            }else b=(TextView)getChildAt(index);
            if(index>used||b.getTag()!=w){
                boolean firstUse=b.getTag()==null;
                b.setTag(w);
                var link=a.session.snapshot.link(w.key());
                String prefix=w.type()==4?"旧键 · ":link.explicit()==null?"同名 · ":"";
                b.setText(caption(w,prefix,group.tag().name(),true));
                b.setContentDescription(description(w));
                b.setTooltipText(b.getContentDescription());
                // Recycling changes the caption much more often than the selection style.
                if(firstUse||b.isSelected()!=a.page().selected.contains(w.key()))mark(b,w);
            }
            return b;
        }
        void update(){
            for(int i=1;i<=used;i++){
                TextView b=(TextView)getChildAt(i);
                Word w=(Word)b.getTag();
                if(b.isSelected()!=a.page().selected.contains(w.key()))mark(b,w);
            }
        }
        void mark(TextView b,Word w){
            boolean selected=a.page().selected.contains(w.key());
            ActionStyle.choice(b,selected);
            Ui.themeText(b,Color.TRANSPARENT);
            b.setPadding(dp(8),dp(3),dp(8),dp(3));
        }
        @Override protected void onMeasure(int w,int h){
            int width=MeasureSpec.getSize(w),x=0,y=0,line=0;
            int cap=MeasureSpec.makeMeasureSpec(width,MeasureSpec.AT_MOST);
            int count=group.words().size(),n=0;
            while(n<count){
                TextView b=chip(n+1,group.words().get(n));
                b.measure(cap,0);
                if(x>0&&x+b.getMeasuredWidth()>width){
                    if(y>0)break;
                    y=line+gap;x=0;line=0;
                }
                if(y>0&&n+1<count){
                    String hint="其余 "+(count-n-1)+" 项";
                    if(!hint.contentEquals(more.getText()))more.setText(hint);
                    more.measure(cap,0);
                    int space=width-x-gap-more.getMeasuredWidth();
                    if(b.getMeasuredWidth()>space){
                        if(x!=0||space<dp(52))break;
                        b.measure(MeasureSpec.makeMeasureSpec(space,MeasureSpec.AT_MOST),0);
                    }
                }
                n++;
                x+=b.getMeasuredWidth()+gap;
                line=Math.max(line,b.getMeasuredHeight());
            }
            if(n<count){
                String label="其余 "+(count-n)+" 项";
                if(!label.contentEquals(more.getText()))more.setText(label);
                more.measure(cap,0);
                while(n>0&&x+more.getMeasuredWidth()>width){
                    x-=getChildAt(n--).getMeasuredWidth()+gap;
                    String remaining="其余 "+(count-n)+" 项";
                    more.setText(remaining);
                    more.measure(cap,0);
                }
                line=Math.max(line,more.getMeasuredHeight());
            }
            used=n;
            for(int i=1;i<getChildCount();i++)getChildAt(i).setVisibility(i<=n?VISIBLE:GONE);
            more.setVisibility(n<count?VISIBLE:GONE);
            setMeasuredDimension(width,y+line);
        }
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            int x=0,y=0,line=0;
            for(int i=1;i<=used+1;i++){
                View v=i>used?more:getChildAt(i);
                if(v.getVisibility()==GONE)continue;
                int width=v.getMeasuredWidth(),height=v.getMeasuredHeight();
                if(x>0&&x+width>getWidth()){y+=line+gap;x=0;line=0;}
                v.layout(x,y,x+width,y+height);
                x+=width+gap;
                line=Math.max(line,height);
            }
        }
    }
}
