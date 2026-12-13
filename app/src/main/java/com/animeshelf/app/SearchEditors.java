package com.animeshelf.app;

import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.*;
import static com.animeshelf.app.SearchDraft.*;

final class SearchEditors {
    private final SearchFilters panel;
    private final GlobalSearchActivity host;
    private final SearchStyle ui;
    private final SearchDraft d;
    private final SearchSpec spec;
    private final List<Runnable> bindings=new ArrayList<>();
    private final String[] sorts={"modified","taken","takenModified","name","rating","size","path"};
    private final String[] groups={"none","day","week","month","year"};
    private String lastUnit;
    private Runnable refreshLookup;
    private LinearLayout matches;
    private Button originButton;
    void originsChanged(){
        if(originButton!=null)originButton.setVisibility(host.originsEnabled?View.VISIBLE:View.GONE);
        if(!host.originsEnabled&&scopeType.equals("origin")){stopLookup();scopeType="";}
    }
    private final Handler handler=new Handler(Looper.getMainLooper());
    private CancellationSignal request;
    private String scopeType="",keyword="",dateKey="minDate";
    private YearMonth month;
    private boolean updating;

    SearchEditors(SearchFilters panel,Bundle state){
        this.panel=panel;host=panel.host;ui=panel.ui;d=panel.draft;spec=d.spec;
        lastUnit="none".equals(spec.grouping)?"day":spec.grouping;
        if(state!=null){
            lastUnit=state.getString("lastUnit",lastUnit);
            scopeType=state.getString("scope","");keyword=state.getString("keyword","");
            dateKey=state.getString("endpoint","minDate");
            if(state.containsKey("month"))month=YearMonth.parse(state.getString("month"));
        }
    }
    void save(Bundle state){
        state.putString("lastUnit",lastUnit);
        state.putString("scope",scopeType);state.putString("keyword",keyword);
        state.putString("endpoint",dateKey);if(month!=null)state.putString("month",month.toString());
    }
    void stopLookup(){
        handler.removeCallbacksAndMessages(null);
        if(request!=null)request.cancel();
        if(matches!=null)matches.removeAllViews();
        request=null;
    }
    void cancel(){
        stopLookup();matches=null;originButton=null;refreshLookup=null;bindings.clear();
    }
    void reset(){scopeType=keyword="";month=null;dateKey="minDate";}
    private void refresh(){
        if(updating)return;
        updating=true;
        try{for(Runnable bind:bindings)bind.run();panel.refresh();}
        finally{updating=false;}
    }
    private String str(int id){return ui.str(id);}
    private void caption(LinearLayout box,String title){
        TextView t=ui.text(title,13,ui.ink,true);t.setPadding(0,ui.dp(10),0,ui.dp(4));box.addView(t);
    }
    private LinearLayout line(LinearLayout parent){
        LinearLayout row=ui.row();parent.addView(row);return row;
    }
    private void equal(View v,int gap){
        var p=new LinearLayout.LayoutParams(0,-2,1);
        p.leftMargin=ui.dp(gap);v.setLayoutParams(p);
    }
    private void compact(Button b,int size){
        b.setPadding(0,ui.dp(2),0,ui.dp(2));b.setMinHeight(0);b.setMinimumHeight(ui.dp(44));
        b.setTextSize(size);
    }
    private SearchWrap section(LinearLayout box,String title){
        if(title!=null)caption(box,title);
        SearchWrap wrap=new SearchWrap(host,true);box.addView(wrap);
        return wrap;
    }
    private CompoundButton option(SearchWrap row,String tag,String label,boolean multiple,
                                  BooleanSupplier selected,Runnable change){
        CompoundButton b=multiple?new CheckBox(host):new RadioButton(host);
        b.setTag(tag);b.setText(label);b.setTextSize(13);b.setGravity(Gravity.CENTER);
        b.setButtonDrawable(null);b.setStateListAnimator(null);b.setIncludeFontPadding(false);
        b.setMinimumWidth(ui.dp(48));b.setMinimumHeight(ui.dp(48));
        b.setOnClickListener(v->{change.run();refresh();});
        row.addView(b,new LinearLayout.LayoutParams(-2,-2));
        var check=ui.drawable("check",ui.accent);
        check.setBounds(0,0,ui.dp(14),ui.dp(14));
        b.setCompoundDrawablePadding(ui.dp(2));
        bindings.add(()->{
            boolean active=selected.getAsBoolean();
            b.setChecked(active);
            ui.surface(b,active?ui.tint:ui.tone,12,active?ui.accent:0,4);
            b.setTextColor(active?ui.accent:ui.ink);
            b.setCompoundDrawablesRelative(active?check:null,null,null,null);
            // Reserve the check width in both states so a choice never moves under the finger.
            int gap=active?0:ui.dp(14)+ui.dp(2);
            b.setPadding(ui.dp(7)+gap/2,ui.dp(7),ui.dp(7)+gap-gap/2,ui.dp(7));
        });
        return b;
    }
    private void flag(LinearLayout box,String key){
        CheckBox check=new CheckBox(host);check.setText(ui.title(key));check.setMinHeight(ui.dp(48));
        check.setOnClickListener(v->{d.edit(key,check.isChecked()?"1":"");refresh();if(refreshLookup!=null)refreshLookup.run();});
        bindings.add(()->{
            check.setChecked(spec.filters.containsKey(key));
            if(key.equals("any")||key.equals("children")){
                String prefix=key.equals("any")?"tag:":"folder:";
                check.setEnabled(spec.filters.keySet().stream().anyMatch(k->k.startsWith(prefix)));
            }
        });
        box.addView(check);
    }
    void open(LinearLayout box,String key){
        presets=null;
        switch(key){
            case COMMON -> common(box);
            case SCOPE -> scope(box);
            case FIELDS -> fields(box);
            case DISPLAY -> display(box);
            case "Rating" -> rating(box);
            case "Date" -> dates(box);
            case "Size","Tags" -> numeric(box,key);
            case "Dimensions" -> {
                endpoints(box,key);
                preset(box,str(R.string.sv_full),key,"1920","1080");
                preset(box,"2K",key,"2560","1440");preset(box,"4K",key,"3840","2160");
            }
            case "Extension" -> {
                input(line(box),"extension",str(R.string.sv_format),"");
                for(String ext:List.of("JPG","PNG","WEBP","GIF"))
                    preset(box,ext,key,ext.toLowerCase(Locale.ROOT),"");
            }
        }
        if(presets!=null){
            Button clear=ui.action(presets,str(R.string.sf_clear),()->{
                d.clear(key);if(key.equals("Date")){month=YearMonth.now();dateKey="minDate";}
                refresh();
            });
            clear.setTag("clear:"+key);clear.setTextColor(ui.accent);compact(clear,12);
            clear.setMinWidth(ui.dp(42));
        }
        refresh();
    }
    private void common(LinearLayout box){
        SearchWrap flags=section(box,null);
        for(String key:List.of("favorite","untagged","pending")){
            option(flags,"flag:"+key,ui.title(key),true,()->spec.filters.containsKey(key),
                    ()->d.edit(key,spec.filters.containsKey(key)?"":"1"));
        }
        for(String key:List.of("type","orientation","rating","stack")){
            String[] values=switch(key){
                case "type"->new String[]{"","image","video","gif"};
                case "orientation"->new String[]{"","landscape","portrait","square"};
                case "rating"->new String[]{"","0","1","2","3","4","5"};
                default->new String[]{"","stacked","none","cover"};
            };
            SearchWrap row=section(box,key.equals("type")?str(R.string.sv_media):ui.title(key));
            for(String value:values){
                boolean rating=key.equals("rating")&&!value.isEmpty();
                if(rating&&value.equals("1")&&host.getResources().getConfiguration().screenWidthDp<560)
                    row=section(box,null);
                String label=rating?ui.rating(value):ui.title(value);
                option(row,key+":"+value,label,false,()->value.equals(d.input(key)),()->d.edit(key,value));
            }
        }
    }
    private String field(GlobalSearch.Category field){return str(R.string.sf_fields).split(",")[field.ordinal()];}
    String fieldSummary(){
        StringJoiner join=new StringJoiner(" · ");
        for(var value:spec.fields)join.add(field(value));return join.toString();
    }
    private SearchWrap choices(LinearLayout box){
        SearchWrap wrap=new SearchWrap(host);box.addView(wrap);
        return wrap;
    }
    private void styleChip(TextView chip,boolean checked,int padding){
        ui.surface(chip,checked?ui.tint:ui.tone,24,checked?ui.accent:ui.rule,5);
        chip.setTextColor(checked?ui.accent:ui.ink);
        chip.setPadding(ui.dp(padding),ui.dp(7),ui.dp(padding),ui.dp(7));
        chip.setMinimumWidth(ui.dp(48));chip.setMinimumHeight(ui.dp(48));
    }
    private void fields(LinearLayout box){
        SearchWrap wrap=choices(box);wrap.setTag("fieldChoices");
        for(var value:new SearchSpec().fields){
            CheckBox chip=new CheckBox(host);
            chip.setButtonDrawable(null);chip.setStateListAnimator(null);
            chip.setText(field(value));chip.setTextSize(13);chip.setGravity(Gravity.CENTER);
            chip.setCompoundDrawablePadding(ui.dp(4));
            var mark=ui.drawable("check",ui.accent);
            mark.setBounds(0,0,ui.dp(15),ui.dp(15));
            chip.setCompoundDrawablesRelative(mark,null,null,null);
            chip.setOnClickListener(v->{
                if(chip.isChecked())spec.fields.add(value);else spec.fields.remove(value);
                refresh();
            });
            bindings.add(()->{
                boolean checked=spec.fields.contains(value);
                chip.setChecked(checked);
                mark.setAlpha(checked?255:0);
                styleChip(chip,checked,12);
            });
            wrap.addView(chip,new LinearLayout.LayoutParams(-2,-2));
        }
        Button all=ui.action(wrap,str(R.string.sf_select_all),()->{d.clear(FIELDS);refresh();});
        all.setTag("allFields");all.setTextColor(ui.accent);all.setMinimumHeight(ui.dp(48));
        all.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
    }
    void resetDisplay(){lastUnit="day";refresh();}
    private void display(LinearLayout box){
        SearchWrap order=section(box,str(R.string.sf_sort));
        String[] labels=str(R.string.sf_sorts).split(",");
        for(int i=0;i<sorts.length;i++){
            String key=sorts[i];
            option(order,"sort:"+key,labels[i],false,()->key.equals(spec.sort),()->spec.sort=key);
        }
        SearchWrap direction=section(box,str(R.string.sf_direction));
        option(direction,"desc",str(R.string.sf_desc),false,()->!spec.ascending,()->spec.ascending=false);
        option(direction,"asc",str(R.string.sf_asc),false,()->spec.ascending,()->spec.ascending=true);
        SearchWrap grouping=section(box,str(R.string.sf_group));
        String[] units=str(R.string.sf_groups).split(",");
        for(int i=0;i<groups.length;i++){
            String unit=groups[i];
            var b=option(grouping,"group:"+unit,units[i],false,()->unit.equals(spec.grouping),()->{
                spec.grouping=unit;
                if(!unit.equals("none"))lastUnit=unit;
            });
            if(i>0)bindings.add(()->b.setVisibility(MediaSections.chronological(spec.sort)?View.VISIBLE:View.GONE));
        }
        // For non-date sorts any non-none value enables the sort's own grouping.
        // Preserve the stored date unit so returning to a date sort restores it.
        var bySort=option(grouping,"group:bySort","",false,()->!"none".equals(spec.grouping),()->spec.grouping=lastUnit);
        bindings.add(()->{
            int label=switch(spec.sort){
                case "name"->R.string.sf_by_name;case "rating"->R.string.sf_by_rating;
                case "size"->R.string.sf_by_size;case "path"->R.string.sf_by_folder;
                default->0;
            };
            bySort.setVisibility(label==0?View.GONE:View.VISIBLE);
            if(label!=0)bySort.setText(label);
        });
        SearchWrap stacks=section(box,str(R.string.sf_stack_mode));
        option(stacks,"fold",str(R.string.live_search_fold),false,()->spec.fold,()->spec.fold=true);
        option(stacks,"plain",str(R.string.live_search_plain),false,()->!spec.fold,()->spec.fold=false);
    }
    private LinearLayout presets;
    private void preset(LinearLayout box,String title,String group,String min,String max){
        if(presets==null||ui.large&&presets.getChildCount()==2){
            presets=line(box);presets.setPadding(0,ui.dp(2),0,0);
        }
        var keys=keys(group);
        Button b=ui.action(presets,title,()->{
            if(group.equals("Extension"))d.edit("extension",min);
            else d.range(group,min,max);
            if(group.equals("Date"))month=YearMonth.from(LocalDate.parse(max));
            refresh();
        });
        equal(b,presets.getChildCount()==1?0:6);compact(b,12);
        bindings.add(()->{
            boolean match=group.equals("Extension")?min.equals(spec.filters.get("extension")):
                    min.equals(d.input(keys.get(0)))&&max.equals(d.input(keys.get(1)));
            ui.mark(b,match,ui.bg,9,5);
        });
    }
    private void rating(LinearLayout box){
        for(String key:keys("Rating")){
            TextView label=ui.text(str(key.startsWith("min")?R.string.sv_low:R.string.sv_high),12,ui.muted,false);
            label.setPadding(0,key.startsWith("max")?ui.dp(5):0,0,0);box.addView(label);
            LinearLayout row=line(box);
            for(String v:List.of("","0","1","2","3","4","5")){
                Button b=ui.action(row,v.isEmpty()?str(R.string.sf_any):v,()->{d.edit(key,v);refresh();});
                compact(b,ui.narrow?12:13);equal(b,v.isEmpty()?0:4);
                b.setContentDescription(label.getText()+" "+(v.isEmpty()?str(R.string.sf_any):ui.rating(v)));
                bindings.add(()->{
                    boolean selected=d.input(key).equals(v);b.setSelected(selected);
                    b.setTextColor(selected?android.graphics.Color.WHITE:ui.ink);
                    ui.surface(b,selected?SearchStyle.BLUE:ui.bg,8,0,4);
                });
            }
        }
        preset(box,str(R.string.sf_unrated),"Rating","0","0");
        preset(box,str(R.string.sf_four),"Rating","4","5");
        preset(box,str(R.string.sf_five),"Rating","5","5");
    }
    private TextWatcher watch(Consumer<String> change){
        return new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){if(!updating)change.accept(text.toString());}
        };
    }
    private void endpoints(LinearLayout box,String group){
        boolean px=group.equals("Dimensions");
        String unit=px?"px":group.equals("Size")?"MB":str(R.string.sf_pieces);
        LinearLayout pair=line(box);
        var config=host.getResources().getConfiguration();
        boolean wrap=px&&(ui.large||ui.narrow)||config.fontScale>1.35f&&config.screenWidthDp<420;
        if(wrap)pair.setOrientation(LinearLayout.VERTICAL);
        List<String> names=keys(group);
        input(pair,names.get(0),str(px?R.string.sv_minwidth:R.string.sv_min),unit);
        if(!wrap){
            TextView divider=ui.text(px?"×":"–",14,ui.muted,false);divider.setGravity(Gravity.CENTER);
            pair.addView(divider,new LinearLayout.LayoutParams(ui.dp(22),-2));
        }
        input(pair,names.get(1),str(px?R.string.sv_minheight:R.string.sv_max),unit);
    }
    private void input(LinearLayout parent,String key,String hint,String unit){
        LinearLayout box=ui.row();
        boolean stacked=parent.getOrientation()==LinearLayout.VERTICAL;
        var lp=new LinearLayout.LayoutParams(stacked?-1:0,-2,stacked?0:1);
        if(stacked&&parent.getChildCount()>0)lp.topMargin=ui.dp(6);
        parent.addView(box,lp);
        int pad=ui.dp(ui.narrow?6:10);box.setPadding(pad,0,pad,0);
        box.setBackground(ui.shape(ui.bg,10,ui.rule));box.addView(ui.text(hint,12,ui.muted,false));
        EditText field=new EditText(host);field.setTag(key);field.setSingleLine(true);
        field.setTextColor(ui.ink);field.setBackground(null);field.setPadding(ui.dp(2),0,ui.dp(2),0);
        field.setGravity(Gravity.CENTER);field.setTextSize(16);
        field.setOnFocusChangeListener((v,on)->box.setBackground(ui.shape(ui.bg,10,on?ui.accent:ui.rule)));
        field.setMinHeight(ui.dp(44));field.setContentDescription(hint+" "+unit);
        if(!key.equals("extension"))field.setRawInputType(InputType.TYPE_CLASS_NUMBER|
                (key.endsWith("Size")?InputType.TYPE_NUMBER_FLAG_DECIMAL:0));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        field.addTextChangedListener(watch(v->{d.edit(key,v);refresh();}));
        bindings.add(()->{
            String next=d.input(key);
            if(!next.contentEquals(field.getText())){field.setText(next);field.setSelection(field.length());}
        });
        box.addView(field,new LinearLayout.LayoutParams(0,-2,1));
        if(!unit.isEmpty())box.addView(ui.text(unit,12,ui.muted,false));
    }
    private int ticks(String key,int scale){
        try{return new BigDecimal(d.input(key)).multiply(BigDecimal.valueOf(scale))
                .min(BigDecimal.valueOf(Integer.MAX_VALUE)).max(BigDecimal.ZERO).intValue();}
        catch(NumberFormatException e){return 0;}
    }
    private void numeric(LinearLayout box,String group){
        boolean size=group.equals("Size");int scale=size?2:1;
        endpoints(box,group);
        SearchRange range=new SearchRange(ui);box.addView(range,new LinearLayout.LayoutParams(-1,ui.dp(44)));
        List<String> keys=keys(group);
        for(String key:keys){
            String hint=str(key.startsWith("min")?R.string.sf_low:R.string.sf_high)+(size?" MB":"");
            SeekBar bar=range.thumb(key.startsWith("min")?0:1);bar.setContentDescription(ui.title(group)+" "+hint);bar.setTag("slider:"+key);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
                public void onProgressChanged(SeekBar b,int value,boolean user){
                    if(updating)return;
                    d.edit(key,BigDecimal.valueOf(value).divide(BigDecimal.valueOf(scale)).toPlainString());refresh();
                }
            });
            bindings.add(()->{
                int max=Math.max(size?40:30,Math.max(ticks(keys.get(0),scale),ticks(keys.get(1),scale)));
                bar.setMax(max);bar.setKeyProgressIncrement(1);
                bar.setContentDescription(ui.title(group)+" "+hint+" "+(d.input(key).isEmpty()?str(R.string.sf_any):d.input(key)));
                bar.setProgress(d.input(key).isEmpty()&&key.startsWith("max")?max:ticks(key,scale));
            });
        }
        bindings.add(range::update);
        String unit=size?" MB":" "+str(R.string.sf_pieces);
        preset(box,size?"≤ 1 MB":str(R.string.sf_untagged),group,size?"":"0",size?"1":"0");
        preset(box,"1–5"+unit,group,"1","5");
        preset(box,"≥ 10"+unit,group,"10","");
    }
    private LocalDate date(String key){
        try{return LocalDate.parse(d.input(key));}catch(DateTimeException ignored){return null;}
    }
    private void dates(LinearLayout box){
        if(month==null){
            LocalDate value=date(dateKey);
            if(value==null)value=date("maxDate");
            month=value==null?YearMonth.now():YearMonth.from(value);
        }
        LinearLayout endpoints=line(box);
        for(String endpoint:keys("Date")){
            String title=str(endpoint.startsWith("min")?R.string.sf_start:R.string.sf_end);
            if(endpoint.startsWith("max")){
                TextView to=ui.text(str(R.string.sv_to),13,ui.ink,false);to.setGravity(Gravity.CENTER);
                endpoints.addView(to,new LinearLayout.LayoutParams(ui.dp(28),-2));
            }
            Button b=ui.action(endpoints,title,()->{
                dateKey=endpoint;if(date(endpoint)!=null)month=YearMonth.from(date(endpoint));refresh();
            });
            b.setOnLongClickListener(v->{d.edit(endpoint,"");dateKey=endpoint;refresh();return true;});
            compact(b,13);equal(b,0);
            bindings.add(()->{
                String value=d.input(endpoint).replace('-','.');
                b.setText(value.isEmpty()?title:value);b.setContentDescription(title+" "+value);
                boolean selected=dateKey.equals(endpoint);b.setSelected(selected);
                b.setTextColor(selected?ui.accent:ui.ink);ui.surface(b,ui.bg,8,selected?ui.accent:0,1);
            });
        }
        LinearLayout nav=line(box);
        ui.icon(nav,"left",str(R.string.sf_prev),ui.ink,17,44,()->{month=month.minusMonths(1);refresh();});
        TextView title=ui.text("",14,ui.ink,true);title.setGravity(Gravity.CENTER);
        nav.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ui.icon(nav,"left",str(R.string.sf_next),ui.ink,17,44,()->{month=month.plusMonths(1);refresh();}).setRotation(180);
        Locale locale=host.getResources().getConfiguration().getLocales().get(0);
        LinearLayout weeks=TagUi.column(host);box.addView(weeks);
        LinearLayout days=line(weeks);days.setTag("weekdays");
        for(DayOfWeek day:DayOfWeek.values()){
            TextView label=ui.text(day.getDisplayName(java.time.format.TextStyle.NARROW,locale),12,ui.muted,false);
            label.setGravity(Gravity.CENTER);label.setMinHeight(ui.dp(23));days.addView(label);
            equal(label,day==DayOfWeek.MONDAY?0:4);
        }
        List<Button> cells=new ArrayList<>();
        for(int week=0;week<6;week++){
            LinearLayout line=ui.row();weeks.addView(line);
            for(int day=0;day<7;day++){
                Button b=ui.action(line,"",()->{});compact(b,13);
                equal(b,day==0?0:4);cells.add(b);
            }
        }
        bindings.add(()->{
            title.setText(month.format(DateTimeFormatter.ofPattern(locale.getLanguage().equals("zh")?"uuuu 年 M 月":"uuuu MMMM",locale)));
            LocalDate start=date("minDate"),end=date("maxDate");
            int first=month.atDay(1).getDayOfWeek().getValue()-1;
            for(int i=0;i<cells.size();i++){
                Button b=cells.get(i);int day=i-first+1;
                boolean show=day>0&&day<=month.lengthOfMonth();
                b.setVisibility(show?View.VISIBLE:View.INVISIBLE);
                if(i%7==0)((View)b.getParent()).setVisibility(day>month.lengthOfMonth()?View.GONE:View.VISIBLE);
                if(!show)continue;
                LocalDate value=month.atDay(day);
                b.setText(ui.number(day));b.setContentDescription(value.toString());
                boolean edge=value.equals(start)||value.equals(end);
                boolean between=start!=null&&end!=null&&value.isAfter(start)&&value.isBefore(end);
                b.setSelected(edge);b.setTextColor(edge?android.graphics.Color.WHITE:between?ui.accent:ui.ink);
                ui.surface(b,edge?SearchStyle.BLUE:between?ui.tint:ui.bg,8,0,2);
                b.setOnClickListener(v->{
                    d.edit(dateKey,value.toString());
                    if(dateKey.equals("minDate"))dateKey="maxDate";
                    refresh();
                });
            }
        });
        LocalDate today=LocalDate.now();
        for(int daysBack:new int[]{7,30,0}){
            int label=daysBack==7?R.string.sf_week:daysBack==30?R.string.sf_month:R.string.sf_year;
            preset(box,str(label),"Date",(daysBack==0?today.withDayOfYear(1):today.minusDays(daysBack-1)).toString(),today.toString());
            presets.getChildAt(presets.getChildCount()-1).setTag(daysBack==7?"week":daysBack==30?"month":"year");
        }
    }
    private void scope(LinearLayout box){
        LinearLayout selected=ui.strip(box);
        LinearLayout types=choices(box),finder=TagUi.column(host);
        SearchWrap flags=choices(box);flags.setTag("scopeFlags");
        flag(flags,"children");flag(flags,"any");
        box.addView(finder);
        Runnable render=()->{
            selected.removeAllViews();
            for(var pair:spec.filters.entrySet())if(pair.getKey().contains(":")){
                String key=pair.getKey();LinearLayout chip=ui.pill(selected);
                String title=ui.label(d,key);
                caption(chip,title);
                ui.icon(chip,"close",str(R.string.live_search_remove)+title,ui.accent,()->{
                    d.clear(key);stopLookup();finder.removeAllViews();refreshLookup=null;scopeType="";refresh();
                });
            }
        };
        bindings.add(render);
        for(String type:List.of("tag","exclude","album","folder","origin")){
            int kind=switch(type){case "album"->3;case "folder"->4;case "origin"->5;default->2;};
            Button b=ui.action(types,ui.title(type),()->{
                keyword="";scopeType=type;finder(finder,type,kind,true);refresh();
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            bindings.add(()->{
                b.setSelected(type.equals(scopeType));
                styleChip(b,b.isSelected(),8);
            });
            b.setTag("lookup:"+(type.equals("exclude")?"exclude":kind));
            if(type.equals("origin")){
                originButton=b;b.setVisibility(host.originsEnabled?View.VISIBLE:View.GONE);
            }
            if(type.equals(scopeType))finder(finder,type,kind,false);
        }
    }
    private void finder(LinearLayout box,String type,int kind,boolean active){
        stopLookup();box.removeAllViews();
        EditText input=new EditText(host);input.setSingleLine();input.setMinHeight(ui.dp(48));
        input.setHint(str(R.string.sf_lookup)+" · "+ui.title(type));input.setText(keyword);box.addView(input);
        LinearLayout results=TagUi.column(host);matches=results;box.addView(results);
        Runnable lookup=new Runnable(){
            @Override public void run(){
                if(!panel.sheet.isShowing()||!scopeType.equals(type)||kind==5&&!host.originsEnabled)return;
                if(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(input.getText())>=0){
                    handler.postDelayed(this,100);return;
                }
                if(!d.valid()){caption(results,str(R.string.sf_error));return;}
                CancellationSignal token=request=new CancellationSignal();
                host.choose(spec,keyword,kind,token,found->{
                    if(token.isCanceled()||!panel.sheet.isShowing())return;
                    if(found.isEmpty())caption(results,str(R.string.sf_nothing));
                    for(var hit:found){
                        String key=type.equals("exclude")?hit.key().replace("tag:","exclude:"):hit.key();
                        Button button=ui.action(results,hit.label(),()->{
                            if(token.isCanceled())return;
                            spec.filters.put(key,hit.label());refresh();
                            stopLookup();results.removeAllViews();handler.postDelayed(this,180);
                        });
                        button.setEnabled(!spec.filters.containsKey(key));
                    }
                },message->{if(!token.isCanceled()&&panel.sheet.isShowing())caption(results,message);});
            }
        };
        refreshLookup=()->{stopLookup();results.removeAllViews();handler.postDelayed(lookup,180);};
        input.addTextChangedListener(watch(v->{
            keyword=v;stopLookup();results.removeAllViews();handler.postDelayed(lookup,180);
        }));
        if(active)handler.postDelayed(lookup,180);
    }
}
