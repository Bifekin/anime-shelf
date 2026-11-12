package com.animeshelf.app;
import java.util.*;
/** Stable block moves in current display order, independent of selection click order. */
final class OrderDraft {
 final ArrayList<Long> order=new ArrayList<>();final Set<Long> selected=new HashSet<>();List<Long> before,block;Set<Long> moving;boolean dirty;
 OrderDraft(List<Long> ids){order.addAll(ids);}
 void toggle(long id){if(!selected.remove(id))selected.add(id);}
 void begin(long id){before=new ArrayList<>(order);block=new ArrayList<>();Set<Long> targets=selected.contains(id)?selected:Collections.singleton(id);int at=0;for(long value:order){if(targets.contains(value))block.add(value);else if(block.isEmpty())at++;}moving=new HashSet<>(block);order.removeIf(moving::contains);order.addAll(at,block);}
 void place(Long target,boolean after){if(block==null||moving.contains(target))return;order.removeIf(moving::contains);int at=target==null?order.size():order.indexOf(target);if(at<0)at=order.size();else if(after)at++;order.addAll(at,block);}
 void end(boolean accepted){if(before!=null){if(!accepted){order.clear();order.addAll(before);}else dirty|=!before.equals(order);}before=null;block=null;moving=null;}
 void reset(List<Long> ids){order.clear();order.addAll(ids);selected.clear();dirty=true;}
}
