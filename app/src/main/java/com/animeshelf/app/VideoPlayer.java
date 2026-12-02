package com.animeshelf.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Owns the in-window player, audio focus, position memory, and the current clip's foreground lifetime. */
final class VideoPlayer {
    private static final float[] SPEEDS={.5f,.75f,1f,1.25f,1.5f,2f,2.5f,3f};
    private static final float[] CYCLE_SPEEDS={.5f,1f,1.5f,2f};
    private static final int TIMELINE_STEPS=1000;
    private static final long CONTROLS_TIMEOUT_MS=3500;
    private static final int POSITION_CACHE_CAPACITY=64;
    private static final int RESUME_END_THRESHOLD_MS=3000;
    private static final LruCache<String,Integer> POSITION_CACHE=new LruCache<>(POSITION_CACHE_CAPACITY);

    private final Activity owner;
    final VideoStage stage;
    final VideoView video;
    final ViewerButton center,toggle;
    final LinearLayout controls;
    final TextView speedControl;
    private PopupMenu speedMenu;
    private float speed=1f,appliedSpeed=1f;
    private final SeekBar seek;
    private final TextView elapsed,duration;
    private final ProgressBar loading;
    private final VideoSeekPreview seekPreview;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    final BroadcastReceiver noisy=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){pause();}
    };

    private Uri source;
    private MediaPlayer preparedPlayer;
    private boolean foreground,opened,prepared,wantsPlayback,dragging,buffering,failed,ended,hasStarted;
    private boolean frameRendered,previewSeek;
    boolean focusHeld;
    private boolean noisyRegistered;
    final AudioManager.OnAudioFocusChangeListener focusListener=change->{if(focusHeld&&change<0)pause();};
    private int generation,resumePosition,seekTarget=-1,seekInFlight=-1,length;

    private final Runnable hideControls=()->setControls(false);
    private final Runnable showLoading=()->setLoadingVisible(true);
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            if(!wantsPlayback||!controlsVisible()||!prepared)return;
            updateTimeline();
            handler.postDelayed(this,500);
        }
    };

    VideoPlayer(Activity activity,IntConsumer page,Runnable tap,Runnable longPress){
        owner=activity;
        stage=activity.findViewById(R.id.videoStage);
        video=activity.findViewById(R.id.video);
        audio=activity.getSystemService(AudioManager.class);
        activity.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener,handler).build();
        video.setAudioAttributes(attributes);
        video.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
        video.setFocusable(false);
        video.setFocusableInTouchMode(false);
        stage.setOnClickListener(view->tap.run());
        video.setContentDescription("视频，左右滑动切换媒体，长按切换详细信息");
        video.setOnClickListener(view->tap.run());
        View.OnLongClickListener toggleInformation=view->{
            stage.cancelPaging();
            longPress.run();
            return true;
        };
        video.setOnLongClickListener(toggleInformation);
        stage.setOnLongClickListener(toggleInformation);

        stage.mountPreviews(video);
        center=VideoStage.playButton(activity);
        stage.addView(center);
        center.setOnClickListener(view->toggle());

        loading=new ProgressBar(activity);
        loading.setVisibility(View.GONE);
        loading.setContentDescription("正在加载视频");
        stage.addView(loading,new FrameLayout.LayoutParams(Ui.dp(activity,38),Ui.dp(activity,38),Gravity.CENTER));
        stage.moveCenterControls(center,loading);

        controls=new LinearLayout(activity);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPaddingRelative(0,0,Ui.dp(activity,12),0);
        controls.setBackgroundColor(0xb3000000);
        toggle=new ViewerButton(activity);
        controls.addView(toggle,new LinearLayout.LayoutParams(Ui.dp(activity,48),Ui.dp(activity,48)));
        toggle.setOnClickListener(view->toggle());
        elapsed=time(activity);
        duration=time(activity);
        seek=new SeekBar(activity);
        seek.setMax(TIMELINE_STEPS);
        seek.setContentDescription("视频进度");
        controls.addView(elapsed);
        controls.addView(seek,new LinearLayout.LayoutParams(0,Ui.dp(activity,48),1));
        controls.addView(duration);
        speedControl=new TextView(activity);
        speedControl.setGravity(Gravity.CENTER);
        speedControl.setTextSize(13);
        speedControl.setTextColor(Color.WHITE);
        speedControl.setFocusable(true);
        speedControl.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x40ffffff),null,new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        speedControl.setOnClickListener(v->showSpeeds());
        speedControl.setOnLongClickListener(v->{cycleSpeed();return true;});
        updateSpeedControl();
        controls.addView(speedControl,new LinearLayout.LayoutParams(Ui.dp(activity,52),Ui.dp(activity,48)));
        stage.addView(controls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        stage.pageWith(page,controls);
        seekPreview=new VideoSeekPreview(stage,controls,seek);
        seek.setOnTouchListener((view,event)->{
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_CANCEL)finishScrub();
            return false;
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar bar){
                if(!prepared)return;
                dragging=true;
                handler.removeCallbacks(hideControls);
                seekPreview.start(source,timelinePosition(bar.getProgress()),length);
            }
            @Override public void onStopTrackingTouch(SeekBar bar){
                boolean commit=dragging&&prepared;
                finishScrub();
                if(commit)seekFromControls(timelinePosition(bar.getProgress()));
                else updateTimeline();
                refreshTimers();
            }
            @Override public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){
                if(!fromUser||!prepared)return;
                int position=timelinePosition(progress);
                if(dragging){
                    setTime(elapsed,position);
                    seekPreview.progress(position,length);
                }else{
                    seekFromControls(position);
                    refreshTimers();
                }
            }
        });

        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
        activity.findViewById(R.id.viewerBottom).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
        activity.findViewById(R.id.viewerToolbar).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
    }

    private static TextView time(Activity activity){
        TextView label=new TextView(activity);
        label.setTextColor(Color.WHITE);
        label.setTextSize(12);
        setTime(label,0);
        return label;
    }

    static String format(int millis){
        int seconds=Math.max(0,millis)/1000;
        return seconds>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
                :String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
    }

    static void setTime(TextView label,int position){
        int second=Math.max(0,position)/1000;
        if(label.getTag() instanceof Integer shown&&shown==second)return;
        label.setTag(second);
        label.setText(format(position));
    }

    static int rememberedPosition(Uri uri){
        if(uri==null)return 0;
        Integer saved=POSITION_CACHE.get(uri.toString());
        return saved==null?0:Math.max(0,saved);
    }

    static void clearPositionCache(){
        POSITION_CACHE.evictAll();
    }

    private static void clearRememberedPosition(Uri uri){
        if(uri!=null)POSITION_CACHE.remove(uri.toString());
    }

    private void rememberPosition(){
        if(source==null)return;
        String key=source.toString();
        int current=position();
        if(ended||current<=0||(length>0&&length-current<=RESUME_END_THRESHOLD_MS)){
            POSITION_CACHE.remove(key);
        }else{
            POSITION_CACHE.put(key,current);
        }
    }

    void insets(){
        if(stage.getVisibility()!=View.VISIBLE)return;
        View top=owner.findViewById(R.id.viewerToolbar),bottom=owner.findViewById(R.id.viewerBottom);
        FrameLayout.LayoutParams size=(FrameLayout.LayoutParams)stage.getLayoutParams();
        int topMargin=SlideChrome.visible(top)?top.getHeight():0;
        int bottomMargin=SlideChrome.visible(bottom)?bottom.getHeight():0;
        if(size.topMargin!=topMargin||size.bottomMargin!=bottomMargin){
            size.topMargin=topMargin;
            size.bottomMargin=bottomMargin;
            stage.setLayoutParams(size);
        }
    }

    void bind(Models.MediaItem item,int position,boolean play,Drawable poster){
        rememberPosition();
        seekPreview.reset(item.width,item.height);
        stage.bindPoster(poster);
        releaseDecoder();
        source=item.offline?null:Uri.parse(item.uri);
        stage.setVisibility(View.VISIBLE);
        video.setVisibility(source==null?View.GONE:View.VISIBLE);
        wantsPlayback=source!=null&&play;
        dragging=failed=ended=false;
        length=0;
        int restored=position>0?position:rememberedPosition(source);
        resumePosition=Math.max(0,restored);
        hasStarted=resumePosition>1;
        setControls(source!=null);
        if(source!=null&&foreground)openSource();
        insets();
        updateButtons();
    }

    private boolean current(int token){return opened&&generation==token;}

    private void openSource(){
        opened=true;
        int token=++generation;
        setLoading(wantsPlayback);
        video.setOnPreparedListener(player->{
            if(!current(token))return;
            prepared=true;
            preparedPlayer=player;
            seekTarget=seekInFlight=-1;
            length=Math.max(0,video.getDuration());
            if(length>0&&resumePosition>0&&length-resumePosition<=RESUME_END_THRESHOLD_MS){
                resumePosition=0;
                hasStarted=false;
                clearRememberedPosition(source);
            }
            player.setOnSeekCompleteListener(mp->{
                if(current(token)&&mp==preparedPlayer)completeSeek(token);
            });
            setLoading(false);
            if(wantsPlayback)startPlayback();
            else{
                if(resumePosition>0)requestSeekFrame(resumePosition);
                updateButtons();
            }
        });
        video.setOnCompletionListener(player->{
            if(!current(token))return;
            ended=true;
            seekTarget=seekInFlight=-1;
            resumePosition=length;
            clearRememberedPosition(source);
            wantsPlayback=false;
            releaseFocus();
            setLoading(false);
            setControls(true);
        });
        video.setOnInfoListener((player,what,extra)->{
            if(!current(token))return false;
            if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START)setLoading(wantsPlayback);
            else if(what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START){
                frameRendered=true;
                setLoading(false);
                if(wantsPlayback||previewSeek||hasStarted)revealVideo(token);
            }else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END)setLoading(false);
            else return false;
            return true;
        });
        video.setOnErrorListener((player,what,extra)->{
            if(!current(token))return true;
            resumePosition=position();
            rememberPosition();
            wantsPlayback=false;
            failed=true;
            releaseDecoder();
            setControls(true);
            String hint=(what==MediaPlayer.MEDIA_ERROR_UNSUPPORTED||extra==MediaPlayer.MEDIA_ERROR_UNSUPPORTED)
                    ?"暂不支持此视频编码，可点击播放重试或用外部播放器打开"
                    :"无法播放此视频，可点击播放按钮重试";
            Ui.toast(owner,hint);
            return true;
        });
        video.setVideoURI(source);
    }

    boolean wantsPlayback(){return wantsPlayback;}
    boolean controlsVisible(){return controls.getVisibility()==View.VISIBLE;}

    void setControls(boolean show){
        controls.setVisibility(show&&source!=null?View.VISIBLE:View.GONE);
        updateButtons();
        refreshTimers();
    }

    private void refreshTimers(){
        handler.removeCallbacks(tick);
        handler.removeCallbacks(hideControls);
        if(wantsPlayback&&prepared&&controlsVisible()){
            handler.postDelayed(tick,500);
            if(!dragging)handler.postDelayed(hideControls,CONTROLS_TIMEOUT_MS);
        }
    }

    private void setLoading(boolean on){
        buffering=on;
        handler.removeCallbacks(showLoading);
        if(on)handler.postDelayed(showLoading,160);
        else setLoadingVisible(false);
        updateButtons();
    }

    private void setLoadingVisible(boolean show){
        loading.setVisibility(show?View.VISIBLE:View.GONE);
        updateButtons();
    }

    private void toggle(){
        if(source==null||!foreground)return;
        if(wantsPlayback){pause();return;}
        wantsPlayback=true;
        if(failed){
            failed=false;
            openSource();
        }else if(prepared)startPlayback();
        else setLoading(true);
    }

    private void startPlayback(){
        if(!foreground||!prepared){wantsPlayback=false;updateButtons();return;}
        if(!focusHeld){
            focusHeld=audio==null||audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focusHeld){
                wantsPlayback=false;
                updateButtons();
                Ui.toast(owner,"暂时无法播放声音，请稍后重试");
                return;
            }
            if(!noisyRegistered){
                IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
                if(Build.VERSION.SDK_INT>=33)owner.registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED);
                else owner.registerReceiver(noisy,filter);
                noisyRegistered=true;
            }
        }
        int start=!frameRendered&&seekTarget<0?resumePosition:position();
        if(ended||length>0&&start>=length)seekTo(0);
        else if(!frameRendered&&start>0&&seekTarget<0)seekTo(start);
        video.start();
        hasStarted=true;
        applySpeed();
        if(frameRendered)revealVideo(generation);
        if(owner.getWindow()!=null)owner.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setControls(true);
    }

    private static String speedText(float speed){
        return (speed==(int)speed?Integer.toString((int)speed):Float.toString(speed))+"×";
    }

    private void updateSpeedControl(){
        speedControl.setText(speedText(speed));
        speedControl.setContentDescription("播放倍速 "+speedText(speed));
    }

    private void dismissSpeedMenu(){
        if(speedMenu!=null){
            speedMenu.dismiss();
            speedMenu=null;
        }
    }

    private void showSpeeds(){
        dismissSpeedMenu();
        PopupMenu menu=new PopupMenu(owner,speedControl);
        for(int i=0;i<SPEEDS.length;i++)
            menu.getMenu().add(0,i,i,speedText(SPEEDS[i])).setCheckable(true).setChecked(SPEEDS[i]==speed);
        menu.getMenu().setGroupCheckable(0,true,true);
        menu.setOnMenuItemClickListener(item->{setSpeed(SPEEDS[item.getItemId()]);return true;});
        handler.removeCallbacks(hideControls);
        menu.setOnDismissListener(popup->{if(speedMenu==popup)speedMenu=null;refreshTimers();});
        speedMenu=menu;
        menu.show();
    }

    float speed(){return speed;}

    float cycleSpeed(){
        float next=CYCLE_SPEEDS[0];
        for(float option:CYCLE_SPEEDS){
            if(option>speed+0.001f){
                next=option;
                break;
            }
        }
        setSpeed(next);
        return speed;
    }

    void setSpeed(float requested){
        for(float option:SPEEDS)if(requested==option){
            speed=option;
            if(wantsPlayback&&hasStarted)applySpeed();
            updateSpeedControl();
            return;
        }
    }

    private void applySpeed(){
        if(preparedPlayer==null||speed==appliedSpeed||!Float.isFinite(speed)||speed<=0f)return;
        try{
            preparedPlayer.setPlaybackParams(new android.media.PlaybackParams().allowDefaults().setSpeed(speed).setPitch(1f));
            appliedSpeed=speed;
        }catch(RuntimeException unsupported){
            speed=appliedSpeed;
            updateSpeedControl();
            Ui.toast(owner,"当前视频无法使用该倍速");
        }
    }

    private int timelinePosition(int progress){return (int)((long)length*progress/TIMELINE_STEPS);}

    private void revealVideo(int token){
        stage.postOnAnimation(()->{
            if(current(token)&&frameRendered&&seekInFlight<0)stage.revealVideo();
        });
    }

    private void finishScrub(){
        if(!dragging)return;
        dragging=false;
        seekPreview.end();
    }

    private void seekFromControls(int position){
        previewSeek=true;
        if(frameRendered||wantsPlayback)seekTo(position);
        else{
            // A prepared decoder can report completion on a sparse, unplayed video.
            resumePosition=position;
            ended=false;
            updateTimeline();
        }
        requestSeekFrame(position);
    }

    private void requestSeekFrame(int position){
        if(frameRendered||source==null||length<=0)return;
        int token=generation;
        seekPreview.still(source,position,length,frame->{
            if(current(token)&&!frameRendered)
                stage.showPoster(new BitmapDrawable(owner.getResources(),frame));
        });
    }

    private void seekTo(int position){
        if(preparedPlayer==null)return;
        seekTarget=Math.min(Math.max(position,0),length);
        ended=ended&&seekTarget==length;
        if(seekInFlight<0)dispatchSeek();
        updateTimeline();
    }

    private void dispatchSeek(){
        seekInFlight=seekTarget;
        try{
            preparedPlayer.seekTo((long)seekInFlight,MediaPlayer.SEEK_CLOSEST);
        }catch(IllegalStateException unavailable){
            seekTarget=seekInFlight=-1;
        }
    }

    private void completeSeek(int token){
        if(seekInFlight<0)return;
        if(seekInFlight!=seekTarget)dispatchSeek();
        else seekTarget=seekInFlight=-1;
        if(wantsPlayback||previewSeek||hasStarted)revealVideo(token);
        updateTimeline();
    }

    private void updateButtons(){
        String icon=wantsPlayback?"pause":"videoPlay";
        if(!icon.equals(toggle.kind))toggle.glyph(icon,false);
        String description=failed?"重试播放":wantsPlayback?"暂停视频":ended?"重播视频"
                :hasStarted?"继续播放视频":"播放视频";
        toggle.setContentDescription(description);
        if(!"videoPlay".equals(center.kind))center.glyph("videoPlay",false);
        center.setContentDescription(description);
        center.setVisibility(source!=null&&!wantsPlayback&&loading.getVisibility()!=View.VISIBLE?View.VISIBLE:View.GONE);
        seek.setEnabled(prepared&&length>0);
        updateTimeline();
    }

    private void updateTimeline(){
        if(dragging||!controlsVisible())return;
        int at=position();
        seek.setProgress(length>0?(int)Math.min(TIMELINE_STEPS,(long)at*TIMELINE_STEPS/length):0);
        seek.setSecondaryProgress(prepared?video.getBufferPercentage()*TIMELINE_STEPS/100:0);
        setTime(elapsed,at);
        setTime(duration,length);
    }

    int position(){
        if(ended)return length;
        if(seekTarget>=0)return seekTarget;
        return prepared&&foreground&&(frameRendered||wantsPlayback&&hasStarted)
                ?Math.max(0,video.getCurrentPosition()):resumePosition;
    }

    private void releaseFocus(){
        if(focusHeld&&owner.getWindow()!=null)owner.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(noisyRegistered){
            try{owner.unregisterReceiver(noisy);}catch(IllegalArgumentException ignored){}
            finally{noisyRegistered=false;}
        }
        if(focusHeld){
            focusHeld=false;
            if(audio!=null)audio.abandonAudioFocusRequest(focus);
        }
    }

    private void pause(){
        resumePosition=position();
        rememberPosition();
        wantsPlayback=false;
        if(prepared){
            try{video.pause();}catch(IllegalStateException ignored){}
        }
        releaseFocus();
        if(buffering&&prepared)setLoading(false);
        setControls(true);
    }

    void onResume(){
        foreground=true;
        if(source!=null&&!opened&&!failed)openSource();
    }

    void onPause(){
        finishScrub();
        if(source!=null)pause();
        else releaseFocus();
        foreground=false;
    }

    void onStop(){
        stage.cancelPaging();
        if(source!=null){
            rememberPosition();
            releaseDecoder();
        }else{
            releaseFocus();
        }
    }

    private void releaseDecoder(){
        dismissSpeedMenu();
        finishScrub();
        seekPreview.cancelStill();
        releaseFocus();
        handler.removeCallbacks(tick);
        handler.removeCallbacks(hideControls);
        if(preparedPlayer!=null){
            try{preparedPlayer.setOnSeekCompleteListener(null);}catch(IllegalStateException ignored){}
            preparedPlayer=null;
        }
        prepared=frameRendered=previewSeek=false;
        appliedSpeed=1f;
        stage.coverVideo();
        seekTarget=seekInFlight=-1;
        if(opened){
            opened=false;
            generation++;
            video.setOnPreparedListener(null);
            video.setOnCompletionListener(null);
            video.setOnInfoListener(null);
            video.setOnErrorListener(null);
            try{video.pause();}catch(IllegalStateException ignored){}
            video.suspend();
            video.setVideoURI(null);
        }
        setLoading(false);
    }

    void hide(){
        if(stage.getVisibility()==View.GONE)return;
        rememberPosition();
        source=null;
        wantsPlayback=false;
        stage.bindPoster(null);
        stage.neighbors(null,null);
        releaseDecoder();
        stage.setVisibility(View.GONE);
        video.setVisibility(View.GONE);
    }

    void close(){
        rememberPosition();
        hide();
        releaseDecoder();
        seekPreview.close();
        handler.removeCallbacksAndMessages(null);
    }
}
