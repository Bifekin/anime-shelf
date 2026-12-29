package com.animeshelf.app;

import android.app.Activity;
import java.util.*;
import java.util.function.Consumer;

/** Computes the impact from definitions only, including indirect and excluded references. */
final class AlbumReferences {
    private AlbumReferences() {}

    static void beforeDeletion(Activity a, Collection<Long> ids, boolean groups, boolean recursive,
                               Consumer<String> confirm) {
        var scope=FileTaskMedia.stamp(a);
        var selected=new HashSet<>(ids);
        TaskUi.loadRead(a,"检查智能相册引用",()->affected(AlbumRules.definitions(AppDatabase.get(a)),
                selected,groups,recursive),count->{
            if(!scope.current(a)){Ui.toast(a,"图库已变化，请重新选择");return;}
            confirm.accept(count==0?"":"\n有 "+count+" 个智能相册直接或间接引用这些"+(groups?"标签组":"相册")
                    +"，删除后请核对条件。");
        });
    }

    static int affected(List<Models.Album> definitions, Set<Long> ids, boolean groups, boolean recursive) {
        Map<Long,List<Long>> children=new HashMap<>(), dependents=new HashMap<>();
        Set<Long> removed=new HashSet<>(), affected=new HashSet<>();
        for(var album:definitions){
            if(recursive&&album.parentId!=null)
                children.computeIfAbsent(album.parentId,ignored->new ArrayList<>()).add(album.id);
            if(!album.smart)continue;
            SmartRule rule;
            try{rule=SmartRule.fromJson(album.ruleJson);}
            catch(IllegalArgumentException invalid){continue;}
            Set<Long> albumIds=new HashSet<>(), groupIds=new HashSet<>();
            if(rule.parentOnly&&album.parentId!=null)albumIds.add(album.parentId);
            references(rule.conditions,rule.groups,albumIds,groupIds);
            for(long ref:albumIds)dependents.computeIfAbsent(ref,ignored->new ArrayList<>()).add(album.id);
            if(groups&&!Collections.disjoint(groupIds,ids))affected.add(album.id);
        }
        if(!groups){
            removed.addAll(ids);
            if(recursive)expand(removed,children);
            affected.addAll(removed);
        }
        expand(affected,dependents);
        affected.removeAll(removed);
        return affected.size();
    }

    private static void expand(Set<Long> reached, Map<Long,List<Long>> graph){
        ArrayDeque<Long> queue=new ArrayDeque<>(reached);
        while(!queue.isEmpty()){
            for(long id:graph.getOrDefault(queue.removeFirst(),Collections.emptyList()))
                if(reached.add(id))queue.add(id);
        }
    }

    private static void references(List<SmartRule.Condition> conditions,List<SmartRule.Group> groups,
                                   Set<Long> albums,Set<Long> tags){
        for(var c:conditions){
            try{
                switch(c.field){
                    case "tagGroup" -> tags.add(Long.parseLong(c.value));
                    case "albumRef","albumId" -> albums.add(Long.parseLong(c.value));
                    case "queryScope" -> {
                        var q=SmartSource.parse(c.value);
                        if("album".equals(q.mode))albums.add(q.id);
                    }
                }
            }catch(IllegalArgumentException invalid){/* Unresolvable legacy condition. */}
        }
        for(var g:groups)references(g.conditions,g.groups,albums,tags);
    }
}
