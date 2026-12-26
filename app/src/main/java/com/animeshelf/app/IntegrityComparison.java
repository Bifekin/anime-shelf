package com.animeshelf.app;

import com.animeshelf.app.Integrity.*;
import java.util.*;

/** Field presence matters. Construct rows only for the item open in the compare dialog. */
final class IntegrityComparison {
    private static final int DISPLAY_LIMIT=800;
    private final List<Field> fields=new ArrayList<>();
    private boolean truncated;

    static List<Field> orphan(XmpCodec.Data data) {
        if (data==null) return List.of();
        var compare=new IntegrityComparison();
        compare.external(null,Set.of(),data,"");
        return List.copyOf(compare.fields);
    }

    private String list(Collection<String> tags) {
        if (tags.isEmpty()) return "无";
        StringBuilder text=new StringBuilder();
        for (String tag:tags) {
            if (text.length()+tag.length()+2>DISPLAY_LIMIT) {
                truncated=true;
                return text.append("…（仅展示部分，共 ").append(tags.size()).append(" 个）").toString();
            }
            if (text.length()>0) text.append("、");
            text.append(tag);
        }
        return text.toString();
    }

    private static String rating(Integer rating) {
        return rating==null ? "未提供" : rating+" 星";
    }
    private static String favorite(Boolean favorite) {
        return favorite==null ? "未提供" : favorite ? "已收藏" : "未收藏";
    }

    private void external(Row row,Set<String> local,XmpCodec.Data external,String prefix) {
        boolean has=external.updatesTags();
        Set<String> disk=external.tags;
        String absent="无对应图片";
        if (row==null || !has || disk.isEmpty() || disk.equals(local)) {
            fields.add(new Field(prefix+"标签",row==null ? absent : list(local),
                    !has ? "未提供" : disk.isEmpty() ? "明确为空" : list(disk),row!=null && has && disk.equals(local)));
        } else {
            Set<String> onlyLocal=new LinkedHashSet<>(local);
            onlyLocal.removeAll(disk);
            Set<String> onlyDisk=new LinkedHashSet<>(disk);
            onlyDisk.removeAll(local);
            fields.add(new Field(prefix+"标签差异",list(onlyLocal),list(onlyDisk),false));
            Set<String> common=new LinkedHashSet<>(local);
            common.retainAll(disk);
            if (!common.isEmpty()) {
                String text=list(common);
                fields.add(new Field(prefix+"共有标签",text,text,true));
            }
        }
        fields.add(new Field(prefix+"评分",row==null?absent:rating(row.rating()),rating(external.rating),
                row!=null && Objects.equals(external.rating,row.rating())));
        fields.add(new Field(prefix+"收藏",row==null?absent:favorite(row.favorite()),favorite(external.favorite),
                row!=null && Objects.equals(external.favorite,row.favorite())));
    }

    static Issue build(Row row,Set<String> tags,IntegrityDisk disk,Result result,long epoch,boolean allow) {
        String code=result.code().isEmpty() ? switch (result.state()) {
            case NORMAL -> disk==null ? "图库记录未发现异常" : "无需侧车";
            case VERIFIED -> "已逐项核实";
            case UNCHANGED -> "大小和时间未变";
            default -> "复查结果";
        } : result.code();
        if (result.state()==State.BLOCKED)
            return new Issue(row.id(),code,"暂无法核实","",result.detail(),State.BLOCKED,result.flags());
        var view=new IntegrityComparison();
        Decision grant=null;
        String detail=result.detail();
        if (disk!=null && tags!=null) {
            var documents=disk.documents();
            for (var doc:documents) {
                String prefix=documents.size()==2 ? (doc.legacy() ? "旧名 · " : "规范名 · ") : "";
                if (doc.data()==null) view.fields.add(new Field(prefix+"文件","已保留",
                        doc.error().isEmpty() ? "无法解析" : doc.error(),false));
                else view.external(row,tags,doc.data(),prefix);
            }
            boolean missing=documents.isEmpty() && (result.flags() & Flag.MISSING)!=0;
            if (missing) {
                view.fields.add(new Field("标签",view.list(tags),"无文件",false));
                view.fields.add(new Field("评分",rating(row.rating()),"无文件",false));
                view.fields.add(new Field("收藏",favorite(row.favorite()),"无文件",false));
            }
            if (view.truncated) detail+="\n部分字段过长，已关闭处理入口。";
            Document doc=documents.size()==1 ? documents.get(0) : null;
            if (allow && !view.truncated && disk.exclusive() && disk.originalToken()!=null
                    && !disk.originalToken().isEmpty() && row.relation().isEmpty()
                    && (result.flags() & (Flag.DUAL|Flag.LEGACY|Flag.SHARED|Flag.INVALID|Flag.EMPTY))==0
                    && (missing || doc!=null && !doc.shared() && !doc.legacy() && doc.data()!=null
                        && doc.token()!=null && doc.hash()!=null && doc.hash().length()==64)
                    && !result.code().isEmpty()) {
                grant=new Decision(epoch,row,disk.originalToken(),missing ? null : doc.token(),
                        missing ? null : doc.hash(),Set.copyOf(tags),!missing && SidecarManager.hasCoreFields(doc.data()));
            }
        }
        return new Issue(row.id(),code,row.name(),row.folder(),detail,result.state(),result.flags(),
                List.copyOf(view.fields),grant);
    }
}
