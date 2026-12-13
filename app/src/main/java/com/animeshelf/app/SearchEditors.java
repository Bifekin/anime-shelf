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
    private final String[] groups={"none","day","month","year"};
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
        if(state!=null){
            scopeType=state.getString("scope","");keyword=state.getString("keyword","");
            dateKey=state.getString("endpoint","minDate");
            if(state.containsKey("month"))month=YearMonth.parse(state.getString("month"));
        }
    }
    void save(Bundle state){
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
        TextView t=Ui.muted(host,title);t.setTextSize(14);t.setPadding(0,ui.dp(6),0,0);box.addView(t);
    }
    private Button choice(LinearLayout row,String title,BooleanSupplier checked,Runnable change){
        Button button=ui.action(row,title,()->{change.run();refresh();});
        bindings.add(()->ui.mark(button,checked.getAsBoolean()));
        return button;
    }
    private void options(LinearLayout box,String title,String[] values,String[] labels,Supplier<String> get,Consumer<String> set){
        caption(box,title);
        LinearLayout row=ui.strip(box);
        for(int i=0;i<values.length;i++){
            String value=values[i];
            choice(row,labels[i],()->value.equals(get.get()),()->set.accept(value));
        }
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
        if(ADVANCED.contains(key)){
            LinearLayout tools=ui.row();box.addView(tools);
            tools.setGravity(Gravity.END);
            ui.action(tools,str(R.string.sf_clear),()->{
                d.clear(key);if(key.equals("Date")){month=YearMonth.now();dateKey="minDate";}
                refresh();
            }).setTag("clear:"+key);
        }
        switch(key){
            case COMMON -> common(box);
            case SCOPE -> scope(box);
            case FIELDS -> fields(box);
            case DISPLAY -> display(box);
            case "Rating" -> rating(box);
            case "Date" -> dates(box);
            case "Size","Tags" -> numeric(box,key);
            case "Dimensions" -> {
                input(box,"minWidth",str(R.string.sf_width)+" ≥ px");
                input(box,"minHeight",str(R.string.sf_height)+" ≥ px");
                LinearLayout row=ui.strip(box);
                for(String pair:List.of("1920×1080","2560×1440","3840×2160")){
                    String[] parts=pair.split("×");preset(row,pair,key,parts[0],parts[1]);
                }
            }
            case "Extension" -> {
                input(box,"extension",ui.title(key));
                LinearLayout row=ui.strip(box);
                for(String ext:List.of("JPG","PNG","WEBP","GIF"))
                    choice(row,ext,()->ext.equalsIgnoreCase(spec.filters.get("extension")),()->d.edit("extension",ext));
            }
        }
        refresh();
    }
    private void common(LinearLayout box){
        for(String key:List.of("favorite","untagged","pending"))flag(box,key);
        for(String key:List.of("type","orientation","rating","stack")){
            String[] values=switch(key){
                case "type"->new String[]{"","image","video","gif"};
                case "orientation"->new String[]{"","landscape","portrait","square"};
                case "rating"->new String[]{"","0","1","2","3","4","5"};
                default->new String[]{"","stacked","none","cover"};
            };
            String[] labels=new String[values.length];
            for(int i=0;i<values.length;i++)labels[i]=i>0&&key.equals("rating")?ui.rating(values[i]):ui.title(values[i]);
            options(box,ui.title(key),values,labels,()->d.input(key),v->d.edit(key,v));
        }
    }
    private String field(GlobalSearch.Category field){return str(R.string.sf_fields).split(",")[field.ordinal()];}
    String fieldSummary(){
        StringJoiner join=new StringJoiner(" · ");
        for(var value:spec.fields)join.add(field(value));return join.toString();
    }
    private void fields(LinearLayout box){
        for(var value:new SearchSpec().fields){
            CheckBox c=new CheckBox(host);c.setMinHeight(ui.dp(48));c.setText(field(value));c.setChecked(spec.fields.contains(value));
            c.setOnClickListener(v->{if(c.isChecked())spec.fields.add(value);else spec.fields.remove(value);refresh();});
            box.addView(c);
        }
        ui.action(box,str(R.string.sf_all),()->{
            d.clear(FIELDS);
            for(int i=0;i<box.getChildCount();i++)if(box.getChildAt(i) instanceof CheckBox c)c.setChecked(true);
            refresh();
        });
    }
    private String option(String[] values,int labels,String current){
        int i=Arrays.asList(values).indexOf(current);return i<0?current:str(labels).split(",")[i];
    }
    String displaySummary(){
        return option(sorts,R.string.sf_sorts,spec.sort)+" · "+str(spec.ascending?R.string.sf_asc:R.string.sf_desc)
                +" · "+option(groups,R.string.sf_groups,spec.grouping)+" · "+str(spec.fold?R.string.live_search_fold:R.string.live_search_plain);
    }
    private void display(LinearLayout box){
        options(box,str(R.string.sf_sort),sorts,str(R.string.sf_sorts).split(","),()->spec.sort,v->spec.sort=v);
        options(box,str(R.string.sf_group),groups,str(R.string.sf_groups).split(","),()->spec.grouping,v->spec.grouping=v);
        LinearLayout row=ui.strip(box);
        choice(row,str(R.string.sf_asc),()->spec.ascending,()->spec.ascending=true);
        choice(row,str(R.string.sf_desc),()->!spec.ascending,()->spec.ascending=false);
        choice(row,str(R.string.live_search_fold),()->spec.fold,()->spec.fold=!spec.fold);
    }
    private void preset(LinearLayout row,String title,String group,String min,String max){
        ui.action(row,title,()->{d.range(group,min,max);refresh();}).setTextColor(ui.accent);
    }
    private void rating(LinearLayout box){
        LinearLayout row=ui.strip(box);
        preset(row,str(R.string.sf_unrated),"Rating","0","0");
        preset(row,str(R.string.sf_four),"Rating","4","5");
        preset(row,str(R.string.sf_five),"Rating","5","5");
        for(String key:keys("Rating")){
            caption(box,str(key.startsWith("min")?R.string.sf_low:R.string.sf_high));
            LinearLayout line=ui.strip(box);
            for(String v:List.of("","0","1","2","3","4","5"))
                choice(line,v.isEmpty()?str(R.string.sf_any):v,()->d.input(key).equals(v),()->d.edit(key,v));
        }
    }
    private TextWatcher watch(Consumer<String> change){
        return new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable text){if(!updating)change.accept(text.toString());}
        };
    }
    private void input(LinearLayout box,String key,String hint){
        EditText field=new EditText(host);field.setTag(key);field.setHint(hint);field.setSingleLine(true);
        field.setMinHeight(ui.dp(48));field.setContentDescription(hint);
        if(!key.equals("extension"))field.setRawInputType(InputType.TYPE_CLASS_NUMBER|
                (key.endsWith("Size")?InputType.TYPE_NUMBER_FLAG_DECIMAL:0));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        field.addTextChangedListener(watch(v->{d.edit(key,v);refresh();}));
        bindings.add(()->{
            String next=d.input(key);
            if(!next.contentEquals(field.getText())){field.setText(next);field.setSelection(field.length());}
        });
        box.addView(field);
    }
    private int ticks(String key,int scale){
        try{return new BigDecimal(d.input(key)).multiply(BigDecimal.valueOf(scale))
                .min(BigDecimal.valueOf(Integer.MAX_VALUE)).max(BigDecimal.ZERO).intValue();}
        catch(NumberFormatException e){return 0;}
    }
    private void numeric(LinearLayout box,String group){
        boolean size=group.equals("Size");int scale=size?2:1;
        LinearLayout row=ui.strip(box);
        preset(row,size?"≤1 MB":str(R.string.sf_untagged),group,size?"":"0",size?"1":"0");
        preset(row,size?"1–5 MB":"1–5",group,"1","5");
        preset(row,size?"≥10 MB":"≥10",group,"10","");
        List<String> keys=keys(group);
        for(String key:keys){
            String hint=str(key.startsWith("min")?R.string.sf_low:R.string.sf_high)+(size?" MB":"");
            input(box,key,hint);
            SeekBar bar=new SeekBar(host);bar.setContentDescription(hint);bar.setTag("slider:"+key);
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
                bar.setMax(max);
                bar.setProgress(d.input(key).isEmpty()&&key.startsWith("max")?max:ticks(key,scale));
            });
            box.addView(bar,new LinearLayout.LayoutParams(-1,ui.dp(48)));
        }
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
        LinearLayout presets=ui.strip(box);
        for(int days:new int[]{7,30,0}){
            int label=days==7?R.string.sf_week:days==30?R.string.sf_month:R.string.sf_year;
            ui.action(presets,str(label),()->{
                LocalDate now=LocalDate.now();month=YearMonth.from(now);
                d.range("Date",(days==0?now.withDayOfYear(1):now.minusDays(days-1)).toString(),now.toString());
                refresh();
            }).setTag(days==7?"week":days==30?"month":"year");
        }
        for(String endpoint:keys("Date")){
            LinearLayout row=ui.row();box.addView(row);
            String title=str(endpoint.startsWith("min")?R.string.sf_start:R.string.sf_end);
            Button b=choice(row,title,()->dateKey.equals(endpoint),()->{
                dateKey=endpoint;if(date(endpoint)!=null)month=YearMonth.from(date(endpoint));
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
            bindings.add(()->b.setText(host.getString(R.string.sf_endpoint,title,
                    d.input(endpoint).isEmpty()?str(R.string.sf_any):d.input(endpoint))));
            ui.icon(row,"close",str(R.string.sf_clear)+title,ui.muted,()->{d.edit(endpoint,"");dateKey=endpoint;refresh();});
        }
        LinearLayout nav=ui.row();box.addView(nav);
        ui.icon(nav,"back",str(R.string.sf_prev),ui.accent,()->{month=month.minusMonths(1);refresh();});
        TextView title=Ui.title(host,"",16);title.setGravity(Gravity.CENTER);
        nav.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        ui.icon(nav,"back",str(R.string.sf_next),ui.accent,()->{month=month.plusMonths(1);refresh();}).setRotation(180);
        HorizontalScrollView calendar=new HorizontalScrollView(host);
        LinearLayout weeks=TagUi.column(host);calendar.addView(weeks);box.addView(calendar);
        Locale locale=host.getResources().getConfiguration().getLocales().get(0);
        int cell=Math.max(ui.dp(48),(host.getResources().getDisplayMetrics().widthPixels-ui.dp(40))/7);
        LinearLayout days=ui.row();weeks.addView(days);
        for(DayOfWeek day:DayOfWeek.values()){
            TextView label=Ui.muted(host,day.getDisplayName(java.time.format.TextStyle.NARROW,locale));
            label.setGravity(Gravity.CENTER);days.addView(label,new LinearLayout.LayoutParams(cell,-2));
        }
        List<Button> cells=new ArrayList<>();
        for(int week=0;week<6;week++){
            LinearLayout line=ui.row();weeks.addView(line);
            for(int day=0;day<7;day++){
                Button b=ui.action(line,"",()->{});b.setPadding(0,0,0,0);
                b.setLayoutParams(new LinearLayout.LayoutParams(cell,-2));cells.add(b);
            }
        }
        bindings.add(()->{
            title.setText(month.format(DateTimeFormatter.ofPattern("uuuu MMMM",locale)));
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
                ui.mark(b,start!=null&&end!=null&&!value.isBefore(start)&&!value.isAfter(end));
                if(value.equals(start)||value.equals(end)){
                    b.setBackground(Ui.roundRect(SearchStyle.BLUE,ui.dp(22)));b.setTextColor(android.graphics.Color.WHITE);b.setSelected(true);
                }
                b.setOnClickListener(v->{
                    d.edit(dateKey,value.toString());
                    if(dateKey.equals("minDate"))dateKey="maxDate";
                    refresh();
                });
            }
        });
    }
    private void scope(LinearLayout box){
        LinearLayout selected=ui.strip(box);
        LinearLayout types=ui.strip(box),finder=TagUi.column(host);
        flag(box,"children");flag(box,"any");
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
            Button b=choice(types,ui.title(type),()->type.equals(scopeType),()->{
                keyword="";scopeType=type;finder(finder,type,kind,true);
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
