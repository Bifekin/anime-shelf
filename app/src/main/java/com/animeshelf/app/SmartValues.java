package com.animeshelf.app;

import android.app.*;
import android.database.Cursor;
import android.text.InputType;
import android.widget.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** Typed rule values. Pickers never write album definitions or media metadata. */
final class SmartValues {
    static String folders(Collection<String> paths,boolean descendants){
        if(paths.isEmpty()||paths.size()>200)throw new IllegalArgumentException("请选择 1–200 个文件夹");
        try{JSONArray array=new JSONArray();for(String path:new LinkedHashSet<>(paths)){if(path==null||path.trim().isEmpty()||path.length()>4096)throw new IllegalArgumentException("文件夹路径无效");array.put(path);}return new JSONObject().put("paths",array).put("descendants",descendants).toString();}catch(JSONException e){throw new IllegalArgumentException("文件夹范围无效",e);}
    }
    static LinkedHashSet<String> paths(String value){
        try{JSONObject object=new JSONObject(value);JSONArray array=object.getJSONArray("paths");LinkedHashSet<String> paths=new LinkedHashSet<>();for(int n=0;n<array.length();n++){Object item=array.get(n);if(!(item instanceof String))throw new IllegalArgumentException("文件夹路径无效");paths.add((String)item);}folders(paths,object.getBoolean("descendants"));return paths;}catch(JSONException e){throw new IllegalArgumentException("请选择文件夹范围",e);}
    }
    static boolean descendants(String value){try{return new JSONObject(value).getBoolean("descendants");}catch(Exception e){return false;}}
    static SmartRule.Sql folderSql(String value,boolean exclude){
        List<String> args=new ArrayList<>(),clauses=new ArrayList<>();boolean descendants=descendants(value);
        for(String path:paths(value)){int separator=path.indexOf('|');String volume=separator<0?null:path.substring(0,separator),folder=separator<0?path:path.substring(separator+1);String clause="(";
            if(volume!=null){clause+="m.volume=? COLLATE NOCASE AND ";args.add(volume);}clause+="(m.folder_key=?";args.add(folder);
            if(descendants){clause+=" OR instr(m.folder_key,?)=1";args.add(folder.isEmpty()?"":folder+"/");}clauses.add(clause+"))");
        }return new SmartRule.Sql((exclude?"NOT ":"")+"("+String.join(" OR ",clauses)+")",args);
    }
    static String dateRange(LocalDate from,LocalDate to){
        if(from.isAfter(to))throw new IllegalArgumentException("结束日期不能早于开始日期");ZoneId zone=ZoneId.systemDefault();return new JSONArray().put(from.atStartOfDay(zone).toInstant().toEpochMilli()).put(to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()-1).toString();
    }
    static String number(String text,long multiplier){
        try{BigDecimal n=new BigDecimal(text.trim()).multiply(BigDecimal.valueOf(multiplier));if(n.signum()<0||n.compareTo(BigDecimal.valueOf(Long.MAX_VALUE))>0)throw new Exception();return n.stripTrailingZeros().toPlainString();}catch(Exception e){throw new IllegalArgumentException("请输入有效的非负数值");}
    }
    static String numericValue(String first,String second,long multiplier,boolean range){
        String low=number(first,multiplier);if(!range)return low;String high=number(second,multiplier);if(new BigDecimal(low).compareTo(new BigDecimal(high))>0)throw new IllegalArgumentException("上限不能小于下限");try{return new JSONArray().put(new BigDecimal(low)).put(new BigDecimal(high)).toString();}catch(Exception e){throw new IllegalArgumentException(e);}
    }
    static String display(SmartRule.Condition c){
        if("hasGps".equals(c.field)){if("isEmpty".equals(c.op))return "尚未确认";if("isNotEmpty".equals(c.op))return "已确认";if(c.value==null||c.value.isEmpty())return "";return "1".equals(c.value)||"true".equalsIgnoreCase(c.value)?"带有 GPS 信息":"不带 GPS 信息";}
        String v=c.value;if(v==null||v.isEmpty())return "";try{
            if("folder".equals(c.field)){List<String> names=new ArrayList<>();for(String path:paths(v))names.add(path.replace('|',':'));return String.join("、",names)+(descendants(v)?"（含子目录）":"（仅此目录）");}
            if(c.field.startsWith("date")&&"between".equals(c.op)){JSONArray range=new JSONArray(v);ZoneId zone=ZoneId.systemDefault();return Instant.ofEpochMilli(range.getLong(0)).atZone(zone).toLocalDate()+" 至 "+Instant.ofEpochMilli(range.getLong(1)).atZone(zone).toLocalDate();}
            if("in".equals(c.op)||"notIn".equals(c.op)){JSONArray list=new JSONArray(v);List<String> labels=new ArrayList<>();for(int n=0;n<list.length();n++)labels.add("rating".equals(c.field)?(list.getInt(n)==0?"未评分":list.get(n)+" 星"):list.getString(n));return String.join("、",labels);}
            if("between".equals(c.op)){JSONArray range=new JSONArray(v);return amount(c.field,range.getString(0))+" 至 "+amount(c.field,range.getString(1));}
            if(Arrays.asList("favorite","offline","video").contains(c.field)){boolean yes="1".equals(v)||"true".equalsIgnoreCase(v);return "video".equals(c.field)?(yes?"视频":"图片"):(yes?"是":"否");}
            if("orientation".equals(c.field))return "portrait".equals(v)?"竖图":"landscape".equals(v)?"横图":"square".equals(v)?"方图":v;
            if(Arrays.asList("none","isEmpty","isNotEmpty").contains(c.op))return "";
            if(c.op.startsWith("last"))return v+("lastDays".equals(c.op)?" 天":"lastMonths".equals(c.op)?" 个月":" 年");
            return amount(c.field,v);
        }catch(Exception e){return v==null?"":v;}
    }
    static String amount(String field,String value){
        if("size".equals(field)||"duration".equals(field)){long[] units="size".equals(field)?new long[]{1073741824,1048576,1024,1}:new long[]{60000,1000,1};String[] labels="size".equals(field)?new String[]{"GB","MB","KB","B"}:new String[]{"分钟","秒","毫秒"};BigDecimal n=new BigDecimal(value);for(int i=0;i<units.length;i++)if(n.compareTo(BigDecimal.valueOf(units[i]))>=0||i==units.length-1)return n.divide(BigDecimal.valueOf(units[i]),2,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()+" "+labels[i];}
        if("megapixels".equals(field))return value+" MP";return value;
    }
    static void chooseFolders(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected){
        TaskUi.load(a,"读取文件夹",()->AppDatabase.get(a).getFolderTree(),roots->{if(!active.getAsBoolean())return;LinkedHashMap<String,String> choices=new LinkedHashMap<>();flatten(roots,choices);LinkedHashSet<String> checked=new LinkedHashSet<>();try{checked.addAll(paths(original));}catch(Exception ignored){}for(String path:checked)choices.putIfAbsent(path,path.replace('|',':'));
            List<String> keys=new ArrayList<>(choices.keySet());boolean[] flags=new boolean[keys.size()];for(int i=0;i<flags.length;i++)flags[i]=checked.contains(keys.get(i));CheckBox include=new CheckBox(a);include.setText("包含所选文件夹的子目录");include.setChecked(original.isEmpty()||descendants(original));include.setTextColor(a.getColor(R.color.text));
            LinearLayout heading=new LinearLayout(a);heading.setOrientation(LinearLayout.VERTICAL);heading.setPadding(Ui.dp(a,20),Ui.dp(a,12),Ui.dp(a,12),0);heading.addView(Ui.title(a,"选择文件夹",18));heading.addView(include);
            AlertDialog dialog=new AlertDialog.Builder(a).setCustomTitle(heading).setMultiChoiceItems(choices.values().toArray(new String[0]),flags,(d,n,on)->flags[n]=on).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{List<String> paths=new ArrayList<>();for(int i=0;i<flags.length;i++)if(flags[i])paths.add(keys.get(i));try{selected.accept(folders(paths,include.isChecked()));dialog.dismiss();}catch(Exception e){Ui.toast(a,e.getMessage());}});
        });
    }
    static void flatten(List<Models.FolderNode> nodes,Map<String,String> out){for(Models.FolderNode n:nodes){out.put(n.path,n.path.replace('|',':'));flatten(n.children,out);}}
    static void chooseDate(Activity a,String op,String original,Consumer<String> selected){
        if(op.startsWith("last")){TagUi.input(a,SmartRule.opLabel(op),"数量（1–9999）",original,selected);return;}
        LocalDate today=LocalDate.now();if(!"between".equals(op)){try{today=LocalDate.parse(original);}catch(Exception ignored){}LocalDate seed=today;new DatePickerDialog(a,(p,y,m,d)->selected.accept(LocalDate.of(y,m+1,d).toString()),seed.getYear(),seed.getMonthValue()-1,seed.getDayOfMonth()).show();return;}
        LocalDate[] range={today,today};try{JSONArray array=new JSONArray(original);for(int n=0;n<2;n++)range[n]=Instant.ofEpochMilli(array.getLong(n)).atZone(ZoneId.systemDefault()).toLocalDate();}catch(Exception ignored){}
        LinearLayout form=new LinearLayout(a);form.setOrientation(LinearLayout.VERTICAL);Button from=Ui.button(a,"开始日期 · "+range[0]),to=Ui.button(a,"结束日期 · "+range[1]);form.addView(from);form.addView(to);Button[] buttons={from,to};for(int n=0;n<2;n++){int index=n;buttons[n].setOnClickListener(v->new DatePickerDialog(a,(p,y,m,d)->{range[index]=LocalDate.of(y,m+1,d);buttons[index].setText((index==0?"开始日期 · ":"结束日期 · ")+range[index]);},range[index].getYear(),range[index].getMonthValue()-1,range[index].getDayOfMonth()).show());}
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("日期范围（包含首尾两天）").setView(form).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{try{selected.accept(dateRange(range[0],range[1]));dialog.dismiss();}catch(Exception e){Ui.toast(a,e.getMessage());}});
    }
    static void chooseNumber(Activity a,String field,String op,String original,Consumer<String> selected){
        boolean range="between".equals(op);LinearLayout form=new LinearLayout(a);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(Ui.dp(a,20),0,Ui.dp(a,20),0);EditText low=new EditText(a),high=new EditText(a);for(EditText input:new EditText[]{low,high}){input.setSingleLine(true);input.setTextColor(a.getColor(R.color.text));input.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);}low.setHint(range?"下限":"数值");high.setHint("上限");form.addView(low);if(range)form.addView(high);Spinner units=new Spinner(a);long[] factors="size".equals(field)?new long[]{1,1024,1048576,1073741824}:"duration".equals(field)?new long[]{1,1000,60000}:new long[]{1};String[] labels="size".equals(field)?new String[]{"B","KB","MB","GB"}:"duration".equals(field)?new String[]{"毫秒","秒","分钟"}:new String[]{"megapixels".equals(field)?"MP":"数值"};units.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_spinner_dropdown_item,labels));form.addView(units);
        try{if(range){JSONArray values=new JSONArray(original);low.setText(values.getString(0));high.setText(values.getString(1));}else low.setText(original);}catch(Exception ignored){}
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(SmartRule.fieldLabel(field)+" · "+SmartRule.opLabel(op)).setView(form).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{try{selected.accept(numericValue(low.getText().toString(),high.getText().toString(),factors[units.getSelectedItemPosition()],range));dialog.dismiss();}catch(Exception e){low.setError(e.getMessage());}});
    }
    static void chooseFormats(Activity a,String original,java.util.function.BooleanSupplier active,Consumer<String> selected){
        TaskUi.load(a,"读取图片格式",()->{TreeSet<String> formats=new TreeSet<>(Arrays.asList("jpg","jpeg","png","webp","gif","bmp","heic","avif","mp4"));try(Cursor c=AppDatabase.get(a).getReadableDatabase().rawQuery("SELECT DISTINCT LOWER(extension) FROM media WHERE extension<>''",null)){while(c.moveToNext())formats.add(c.getString(0));}return formats;},formats->{if(!active.getAsBoolean())return;Set<String> checked=new HashSet<>();try{JSONArray array=new JSONArray(original);for(int i=0;i<array.length();i++)checked.add(array.getString(i).toLowerCase(Locale.ROOT));}catch(Exception ignored){if(!original.isEmpty())checked.add(original.replaceFirst("^\\.","").toLowerCase(Locale.ROOT));}formats.addAll(checked);String[] labels=formats.toArray(new String[0]);boolean[] flags=new boolean[labels.length];for(int i=0;i<labels.length;i++)flags[i]=checked.contains(labels[i]);AlertDialog dialog=new AlertDialog.Builder(a).setTitle("选择文件格式（可多选）").setMultiChoiceItems(labels,flags,(d,n,on)->flags[n]=on).setPositiveButton("应用",null).setNegativeButton("取消",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{JSONArray result=new JSONArray();for(int i=0;i<labels.length;i++)if(flags[i])result.put(labels[i]);if(result.length()==0){Ui.toast(a,"请选择文件格式");return;}selected.accept(result.toString());dialog.dismiss();});});
    }
}
