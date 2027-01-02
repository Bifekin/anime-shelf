package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.view.*;
import android.widget.*;
import java.util.*;

final class SelectionActions {
    static String coverLabel(LibraryQuery q){if(q.ratingBucket>=0)return "设置为评级的缩略图";if("modelRecommendations".equals(q.mode))return "设置为模型推荐的缩略图";if("tag".equals(q.mode))return "设置为标签的缩略图";if("album".equals(q.mode)||"smart".equals(q.mode))return "设置为相册的缩略图";return "设置为文件夹的缩略图";}
    private record Options(int archived,boolean offline,boolean canHide,boolean canRestore,boolean sameDirectory,
                           int images,StackRepository.MemberTarget target,Models.MediaItem image,PictureBookmarks.Scope bookmarks) {}

    private static Options inspect(AppDatabase library,List<Long> ids,LibraryQuery q,boolean random){
        var bookmarks=PictureBookmarks.selection(library);
        boolean smart="smart".equals(q.mode),similar=q.similarClusters();
        long stack=0,leader=0;
        String run=null;
        boolean removable=!ids.isEmpty()&&StackUi.targets(ids)==null&&(random||!"stack".equals(q.mode))
                &&!"trash".equals(q.filter)&&!"offline".equals(q.filter);
        boolean canHide=false,canRestore=false,sameDirectory=ids.size()>1,offline=false;
        String directory=null;
        int validImages=0,archived=0;
        for(int start=0;start<ids.size();start+=400){
            String[] args=ids.subList(start,Math.min(ids.size(),start+400)).stream().map(String::valueOf).toArray(String[]::new);
            try(Cursor rows=library.getReadableDatabase().rawQuery(
                    "SELECT hidden,is_video,excluded,volume,relative_path,document_parent,path,deleted,offline,m.stack_id"
                    +(similar?",p.leader,p.run FROM media m LEFT JOIN similar_image_members p"
                            +" ON p.media_id=m.id AND p.run="+ImageSearchIndex.SIMILAR_RUN:" FROM media m")
                    +" WHERE m.id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(rows.moveToNext()){
                    if(rows.getInt(7)!=0){if(smart)archived++;continue;}
                    if(rows.getInt(8)!=0){offline=true;continue;}
                    if(rows.getInt(2)==0){
                        if(rows.getInt(0)==0)canHide=true;else canRestore=true;
                    }
                    if(rows.getInt(1)!=0)continue;
                    if(removable){
                        if(validImages==0){
                            stack=rows.getLong(9);
                            if(similar){leader=rows.getLong(10);run=rows.getString(11);}
                        }
                        removable=stack>0&&stack==rows.getLong(9)&&(!similar||leader>0&&run!=null
                                &&leader==rows.getLong(10)&&run.equals(rows.getString(11)));
                    }
                    validImages++;
                    if(sameDirectory){
                        String next=StackRepository.key(rows.getString(3),rows.getString(4),
                                rows.getString(5),rows.getString(6),rows.getInt(0)!=0);
                        if(directory==null)directory=next;
                        else if(!directory.equals(next))sameDirectory=false;
                    }
                }
            }
        }
        StackRepository.MemberTarget target=null;
        if(removable&&validImages==ids.size()){
            int size=StackRepository.memberCount(library.getReadableDatabase(),stack);
            if(size>=ids.size()&&size>=2)target=new StackRepository.MemberTarget(stack,leader,run,size,
                    FileJobs.epoch(library.context()),com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
        }
        Models.MediaItem image=!offline&&ids.size()==1?new ImageSearchIndex(library).media(ids.get(0)):null;
        return new Options(archived,offline,canHide,canRestore,sameDirectory,validImages,target,image,bookmarks);
    }

    static boolean onlineScope(String filter){
        return !"hidden".equals(filter)&&!"trash".equals(filter)&&!"offline".equals(filter);
    }

    // Search the actual representative only. Never expand a selected card for an external action.
    static void online(Activity a,View button,List<Long> ids,LibraryQuery scope,java.util.function.BooleanSupplier current){
        if(ids.size()!=1||!onlineScope(scope.filter))return;
        long epoch=FileJobs.epoch(a);
        long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
        java.util.function.BooleanSupplier valid=()->button.isAttachedToWindow()
                &&visibility==com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()&&current.getAsBoolean();
        TaskUi.loadRead(a,"核对所选图片",()->{
            ShuffleGrant.require(a,ids);
            var image=new ImageSearchIndex(AppDatabase.get(a)).media(ids.get(0));
            return ids instanceof ShuffleGrant grant&&!grant.allows(image)?null:image;
        },image->{
            if(!valid.getAsBoolean())return;
            if(!OnlineImageSearch.eligible(image)||epoch!=FileJobs.epoch(a)){
                Ui.toast(a,"图片已变化或不可用，请重新选择");return;
            }
            OnlineImageSearch.start(a,image,epoch,null,null,null,valid);
        });
    }

    static PopupMenu show(Activity a,View anchor,List<Long> selection,LibraryQuery source,Runnable done){
        LibraryQuery q=LibraryQuery.parse(source.json());
        List<Long> ids=SelectionUi.snapshot(selection);
        PopupMenu popup=new PopupMenu(a,anchor);
        AppDatabase library=AppDatabase.get(a);
        SelectionUi.check(a,ids,()->inspect(library,ids,q,false),options->{
            if(ids.size()>=BulkMetadataEdit.PAGE&&!anchor.isAttachedToWindow())return;
            populate(a,popup,library,ids,q,done,options,null,anchor.getId()!=R.id.btnMoreViewer);
        });
        return popup;
    }

    static void shuffle(Activity a,View anchor,ShuffleGrant selection,LibraryQuery query,
                        Runnable done,ShuffleActions actions){
        var library=AppDatabase.get(a);
        var popup=new PopupMenu(a,anchor);
        TaskUi.interactionWorker.execute(()->{
            try{
                var options=inspect(library,selection,query,true);
                a.runOnUiThread(()->{
                    if(actions.ready(anchor,selection))
                        populate(a,popup,library,selection,query,done,options,actions,anchor.getId()!=R.id.btnMoreViewer);
                });
            }catch(RuntimeException error){
                a.runOnUiThread(()->{if(actions.ready(anchor,selection))Ui.toast(a,SidecarManager.message(error));});
            }
        });
    }

    private static void ratings(Activity a,Menu menu,List<Long> ids,LibraryQuery q,Runnable done,ShuffleActions shuffle){
        SubMenu ratings=menu.addSubMenu(3,R.id.btnRating,20,"设置评分");
        ratings.getItem().setEnabled(!ids.isEmpty());
        for(int n=0;n<=5;n++){
            int value=n;
            ratings.add(Menu.NONE,100+value,value,value==0?"清除评级":value+" 星")
                    .setOnMenuItemClickListener(item->{
                        if(shuffle!=null)shuffle.rating((ShuffleGrant)ids,value);
                        else StackUi.withScope(a,ids,q,chosen->BatchMenu.value(a,chosen,value,null,done));
                        return true;
                    });
        }
    }

    private static void populate(Activity a,PopupMenu popup,AppDatabase library,List<Long> ids,
                                 LibraryQuery q,Runnable done,Options options,ShuffleActions shuffle,boolean contextSearch){
        Menu menu=popup.getMenu();
        menu.setGroupDividerEnabled(true);
        if(options.archived>0){
            if(shuffle!=null){Ui.toast(a,"选区已变化，请重新选择");return;}
            if(options.archived==ids.size()){
                menu.add(1,20,1,"恢复所选图片").setOnMenuItemClickListener(item->{TrashUi.restore(a,ids);return true;});
                menu.add(6,21,50,"永久删除所选图片").setOnMenuItemClickListener(item->{TrashUi.purge(a,ids);return true;});
            }
            menu.add(2,7,10,"详情").setOnMenuItemClickListener(item->{details(a,ids);return true;});
            popup.show();
            return;
        }
        if(!ids.isEmpty()&&!"trash".equals(q.filter)){
            menu.add(3,R.id.btnAddAlbum,18,"加入普通相册").setOnMenuItemClickListener(item->{
                if(shuffle!=null)shuffle.album((ShuffleGrant)ids);
                else StackUi.withScope(a,ids,q,chosen->AsyncBatch.album(a,chosen,done));
                return true;
            });
        }
        if("offline".equals(q.filter)||options.offline){
            if(shuffle!=null){Ui.toast(a,"选区已变化，请重新选择");return;}
            menu.add(1,7,1,"详情").setOnMenuItemClickListener(item->{
                direct(a,q,7,ids,done);return true;
            });
            menu.add(1,96,0,"重新检查所选媒体").setOnMenuItemClickListener(item->{
                OfflineMedia.start(a,false,ids,false);return true;
            });
            ratings(a,menu,ids,q,done,null);
            popup.show();
            return;
        }
        boolean hasAny=!ids.isEmpty(),single=ids.size()==1;
        boolean canHide=options.canHide,canRestore=options.canRestore,canEdit=options.images>0;
        if(canHide)menu.add(4,12,31,"隐藏所选媒体");
        if(canRestore)menu.add(4,13,32,"取消隐藏（恢复外部可见）");
        boolean groupedMode="duplicates".equals(q.mode)||"similarClusters".equals(q.mode);
        // A folded selection is a single visible image for search. Never expand its members.
        Models.MediaItem image=options.image;
        if(single && image!=null) {
            menu.add(1,11,0,"以图搜图").setOnMenuItemClickListener(item->{
                if(shuffle!=null)shuffle.action((ShuffleGrant)ids,11,options.target);
                else a.startActivity(new Intent(a,com.animeshelf.app.imagesearch.ImageSearchActivity.class)
                        .putExtra("imageSearchSource",image.id));
                return true;
            });
            if(contextSearch && OnlineImageSearch.eligible(image) && onlineScope(q.filter)) {
                long epoch=library.fileEpoch();
                long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
                menu.add(1,15,1,OnlineImageSearch.LABEL).setOnMenuItemClickListener(item->{
                    if(shuffle!=null)shuffle.online((ShuffleGrant)ids,image,epoch);
                    else OnlineImageSearch.start(a,image,epoch,null,null,null,
                            ()->visibility==com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision());
                    return true;
                });
            }
        }
        menu.add(1,7,2,"详情").setEnabled(hasAny);
        if(single)menu.add(1,8,3,"在文件夹中显示");
        menu.add(2,1,10,"移动").setEnabled(hasAny);
        menu.add(2,0,11,"复制").setEnabled(hasAny);
        if(single&&canEdit)menu.add(2,9,12,"裁剪");
        if(canEdit)menu.add(2,14,13,"旋转");
        if(canEdit&&!"hidden".equals(q.filter)&&!"trash".equals(q.filter)&&!"offline".equals(q.filter))
            menu.add(3,48,19,R.string.origin_set);
        menu.add(6,5,49,"还原磁盘上的元数据").setEnabled(hasAny);
        ratings(a,menu,ids,q,done,shuffle);
        if(canEdit&&!"trash".equals(q.filter)&&!"hidden".equals(q.filter))
            menu.add(3,PictureBookmarks.MENU,21,PictureBookmarks.page(q)?"移除图片书签":"添加到图片书签");
        if("album".equals(q.mode))menu.add(6,44,48,"移出当前相册");
        if(!groupedMode&&shuffle==null&&!LibraryInsights.MODE.equals(q.mode))menu.add(3,2,22,"设置自定义排序").setEnabled(hasAny);
        if(single&&!groupedMode&&CategoryCovers.currentAction(q)!=null)menu.add(3,6,23,coverLabel(q));
        if(!"offline".equals(q.filter)&&!"trash".equals(q.filter)&&!"videos".equals(q.filter)){
            menu.add(4,10,30,"移入加密保险箱").setEnabled(hasAny);
        }
        StackSelection.Targets stacks=StackUi.targets(ids);
        boolean stackGrid=shuffle==null&&"stack".equals(q.mode);
        long viewedStack=0;
        if(single&&ids instanceof ShuffleGrant grant)viewedStack=grant.stack(ids.get(0));
        else if(single&&!stackGrid&&q.canFoldStacks()){
            Models.MediaItem selected=image!=null?image:library.getMedia(ids.get(0));
            if(selected!=null)viewedStack=selected.stackId;
        }
        if(stackGrid){
            if(single)menu.add(5,45,5,"设为主图");
            menu.add(5,46,6,"移出此版本组");
        }else{
            if(options.target!=null&&(shuffle==null||!shuffle.folded()))menu.add(5,50,8,R.string.similar_unstack);
            else if(options.target==null&&options.images>=2){
                boolean similar="similarClusters".equals(q.mode);
                if(options.sameDirectory)menu.add(5,40,4,similar?"合并为版本堆叠":"堆叠为版本组");
                else if(!"hidden".equals(q.filter)&&!options.canRestore&&options.images==ids.size())
                    menu.add(5,47,4,similar?"汇聚并合并为堆叠":StackConvergeCoordinator.TITLE);
            }
            if(viewedStack>0){
                menu.add(5,45,5,"设为主图");
                if(shuffle==null||!"stack".equals(q.mode))menu.add(5,41,6,"查看版本组");
            }
            if((stacks!=null&&!q.similarClusters())||(shuffle!=null&&shuffle.folded())){
                menu.add(5,42,7,"逐组快选主图");
                menu.add(6,43,47,R.string.stack_dissolve);
            }
        }
        long openStack=viewedStack;
        popup.setOnMenuItemClickListener(item->{
            if(item.hasSubMenu())return false;
            int n=item.getItemId();
            if(shuffle!=null){shuffle.action((ShuffleGrant)ids,n,options.target);return true;}
            switch(n){
                case PictureBookmarks.MENU:
                    boolean add=!PictureBookmarks.page(q);
                    PictureBookmarks.submit(a,options.bookmarks,ids,null,add,result->{
                        if(!add&&result.changed()>0)done.run();
                    });
                    break;
                case 50:StackUi.removeMembers(a,ids,q,options.target,done);break;
                case 48:OriginUi.batch(a,ids,q,done);break;
                case 40:StackUi.withScope(a,ids,q,chosen->StackUi.form(a,chosen,q,done));break;
                case 47:StackUi.withScope(a,ids,q,chosen->StackConflictWorkbenchDialog.showSingle(a,chosen,q,done));break;
                case 41:StackUi.openStackGrid(a,openStack,q);break;
                case 42:if(stacks!=null)StackCoverQuickPicker.show(a,stacks.stacks,q);break;
                case 43:if(stacks!=null)StackUi.confirmDissolve(a,stacks,q,done);break;
                case 45:StackUi.cover(a,stackGrid?q.id:openStack,ids.get(0),q,done);break;
                case 46:StackUi.remove(a,ids,q,done);break;
                case 2:CustomOrder.show(a,q,ids,done);break;
                case 6:case 7:case 8:direct(a,q,n,ids,done);break;
                case 9:a.startActivity(new Intent(a,EditorActivity.class).putExtra("id",ids.get(0)));break;
                case 1:
                    if(stacks==null)FileActionUi.perform(a,ids,"move");
                    else{
                        boolean whole=StackUi.wholeGroupEnabled(a);
                        StackUi.withScope(a,ids,q,chosen->Ui.confirm(a,a.getString(R.string.selection_move_scope),
                                StackUi.scopeSummary(a,whole,chosen.size()),()->{
                                    if(StackUi.sameScope(a,whole))FileActionUi.perform(a,chosen,"move");
                                }));
                    }
                    break;
                default:StackUi.withScope(a,ids,q,chosen->direct(a,q,n,chosen,done));
            }
            return true;
        });popup.show();
    }

    static void direct(Activity a,LibraryQuery q,int action,List<Long> ids,Runnable done){
        switch(action){
            case 6:CategoryCovers.current(a,q,ids.get(0),done);break;
            case 7:if(ids.size()==1)MediaDetails.show(a,ids.get(0),q);else details(a,ids);break;
            case 8:
                Models.MediaItem media=AppDatabase.get(a).getMedia(ids.get(0));
                if(media!=null){
                    LibraryQuery folder=new LibraryQuery();
                    folder.mode="folder";folder.folder=media.volume+"|"+FolderUtils.normalize(media.relativePath);
                    a.startActivity(new Intent(a,GalleryActivity.class).putExtra("query",folder.json()).putExtra("title",media.relativePath));
                }
                break;
            case 0:FileActionUi.perform(a,ids,"copy");break;
            case 4:case 5:metadata(a,ids,action==5,done);break;
            case 10:VaultActivity.fromGallery(a,ids);break;
            case 12:case 13:com.animeshelf.app.hidden.HiddenUi.gallery(a,ids,action==12,done);break;
            case 14:RotateSheet.batch(a,ids,done);break;
            case 44:Ui.confirm(a,"移出当前相册","将解除所选图片与当前相册的关联。",()->
                    TaskUi.notice(a,"移出相册",p->{ShuffleGrant.require(a,ids);int count=AlbumMembers.change(a,q.id,ids,true);return "已移出 "+count+" 张";},done));
                break;
        }
    }

    static void metadata(Activity a,List<Long> ids,boolean restore,Runnable done){
        if(!restore){Ui.confirm(a,"保存元数据","将所选图片的图库标注写入 XMP。外部冲突保留供核对。",()->MetadataSave.start(a,ids,false));return;}
        List<Long> approved=ids instanceof ShuffleGrant?ids:List.copyOf(new LinkedHashSet<>(ids));
        long epoch=AppDatabase.get(a).fileEpoch();
        Ui.confirmDanger(a,"还原磁盘上的元数据","将按磁盘 XMP 还原所选 "+approved.size()+" 项的标签、评分和收藏。"
                +"\n\n没有外部 XMP 的项目会清空这三项，未保存的修改将丢失。读取失败的项目保留原标注。暂停后可在「元数据任务」继续还原。",()->{
            android.content.Context context=a.getApplicationContext();
            String task=UUID.randomUUID().toString();
            TaskUi.result(a,"还原元数据",p->{
                MetadataWriteBatch batch=new MetadataWriteBatch(context);
                MetadataWriteBatch.Run run=null;
                try{
                    synchronized(SidecarManager.LOCK){
                        if(batch.db.fileEpoch()!=epoch)throw new IllegalStateException("图库已更换，请重新选择图片");
                        ShuffleGrant.require(context,approved);
                        run=batch.createRestore(approved);
                    }
                    String tag=Long.toString(run.id);
                    MetadataWriteService.createChannel(context);
                    MetadataWriteService.dialogProgress(context,tag,"正在还原元数据");
                    var updates=new TaskFeedback.Updates();
                    run=batch.run(run.id,new MetadataWriteBatch.Progress(){
                        @Override public boolean stopped(){return p.cancelled||a.isDestroyed();}
                        @Override public void update(MetadataWriteBatch.Run current){
                            String text=MetadataWriteService.progressText(current);
                            p.set(text);
                            if(updates.due(text))MetadataWriteService.dialogProgress(context,tag,text);
                        }
                    });
                    String result=MetadataWriteService.restoreOutcome(run);
                    MetadataWriteService.showResult(context,tag,result,result,
                            MetadataWriteService.needsReview(run));
                }catch(Exception error){
                    String reason=SidecarManager.message(error);
                    String result=run==null?"还原未启动":"元数据还原已停止";
                    if(run!=null)try{result=MetadataWriteService.restoreOutcome(batch.get(run.id));}
                    catch(RuntimeException unavailable){android.util.Log.w("MetadataRestore","Cannot read batch result",unavailable);}
                    MetadataWriteService.showResult(context,run==null?task:Long.toString(run.id),
                            result+" · "+reason,result+" · "+reason,true);
                }
                context.sendBroadcast(new Intent(context.getPackageName()+".FILES_CHANGED").setPackage(context.getPackageName()));
                return true;
            },ignored->done.run());
        });
    }
    static void details(Activity a,List<Long> ids){if(ids.size()==1){MediaDetails.show(a,ids.get(0));return;}
        if(ids instanceof ShuffleGrant grant){
            TaskUi.loadRead(a,"详情",grant::totalBytes,bytes->showDetails(a,"所选图片："+grant.size()+" 张\n总大小："+Ui.size(bytes)));
            return;
        }
        TaskUi.load(a,"详情",()->{AppDatabase db=AppDatabase.get(a);List<Models.MediaItem> rows=new ArrayList<>();for(long id:ids){Models.MediaItem m=db.getMedia(id);if(m!=null)rows.add(m);}return rows;},rows->{
        long size=0;for(Models.MediaItem m:rows)size+=m.size;String message="所选图片："+rows.size()+" 张\n总大小："+Ui.size(size);if(rows.size()==1){Models.MediaItem m=rows.get(0);message="文件："+m.name+"\n尺寸："+m.width+" × "+m.height+"\n大小："+Ui.size(m.size)+"\n修改时间："+Ui.date(m.dateModified)+"\n路径："+m.path+"\n评分："+m.rating+" · 收藏："+(m.favorite?"是":"否");}
        showDetails(a,message);
    });}
    private static void showDetails(Activity a,String message){
        AlertDialog dialog=new GalleryDialogBuilder(a).setTitle("详情").setMessage(message).setPositiveButton("关闭",null).show();TextView text=dialog.findViewById(android.R.id.message);if(text!=null){text.setLineSpacing(Ui.dp(a,3),1.08f);text.setTextIsSelectable(true);}
    }
}
