package com.animeshelf.app;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** In-window controls avoid MediaController's separately positioned floating window. */
final class VideoPlayer {
    final Activity owner;final FrameLayout stage;final VideoView video;final ViewerButton center,toggle;
    final LinearLayout controls;final SeekBar seek;final TextView elapsed,duration;
    final android.media.AudioManager.OnAudioFocusChangeListener focusListener=change->{if(change<0)pause();};
    final android.media.AudioManager audio;final android.media.AudioFocusRequest focus;boolean focusHeld,noisyRegistered;
    final android.content.BroadcastReceiver noisy=new android.content.BroadcastReceiver(){public void onReceive(android.content.Context c,android.content.Intent i){pause();}};
    final Handler handler=new Handler(Looper.getMainLooper());boolean prepared,started,requested,dragging,active;int resumePosition;
    final Runnable tick=new Runnable(){public void run(){if(!active)return;update();if(video.isPlaying())handler.postDelayed(this,500);}};
    VideoPlayer(Activity a){owner=a;audio=a.getSystemService(android.media.AudioManager.class);a.setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);android.media.AudioAttributes attributes=new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build();focus=new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(focusListener,handler).build();stage=a.findViewById(R.id.videoStage);video=a.findViewById(R.id.video);video.setAudioAttributes(attributes);video.setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE);
        android.content.IntentFilter noise=new android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY);if(Build.VERSION.SDK_INT>=33)a.registerReceiver(noisy,noise,android.content.Context.RECEIVER_NOT_EXPORTED);else a.registerReceiver(noisy,noise);noisyRegistered=true;
        center=new ViewerButton(a);center.glyph("videoPlay",false);center.setContentDescription("播放视频");stage.addView(center,new FrameLayout.LayoutParams(Ui.dp(a,72),Ui.dp(a,72),Gravity.CENTER));center.setBackground(Ui.roundRect(0xaa000000,Ui.dp(a,36)));center.setOnClickListener(v->toggle());
        controls=new LinearLayout(a);controls.setOrientation(LinearLayout.VERTICAL);controls.setGravity(Gravity.CENTER_HORIZONTAL);controls.setBackgroundColor(0xb3000000);
        toggle=new ViewerButton(a);controls.addView(toggle,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));toggle.setOnClickListener(v->toggle());
        LinearLayout timeline=new LinearLayout(a);timeline.setGravity(Gravity.CENTER_VERTICAL);timeline.setPadding(Ui.dp(a,12),0,Ui.dp(a,12),0);elapsed=time(a);duration=time(a);seek=new SeekBar(a);seek.setMax(1000);seek.setContentDescription("视频进度");timeline.addView(elapsed);timeline.addView(seek,new LinearLayout.LayoutParams(0,Ui.dp(a,40),1));timeline.addView(duration);controls.addView(timeline,new LinearLayout.LayoutParams(-1,Ui.dp(a,40)));stage.addView(controls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar s){dragging=true;}public void onStopTrackingTouch(SeekBar s){if(prepared)video.seekTo((int)((long)Math.max(0,video.getDuration())*s.getProgress()/1000));dragging=false;update();}public void onProgressChanged(SeekBar s,int n,boolean user){if(user&&prepared)elapsed.setText(format((int)((long)Math.max(0,video.getDuration())*n/1000)));}});
        video.setOnClickListener(v->{controls.setVisibility(controls.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);if(!started)center.setVisibility(View.VISIBLE);});
        video.setOnPreparedListener(mp->{prepared=true;mp.setLooping(false);mp.setOnSeekCompleteListener(player->{if(active&&prepared)update();});video.seekTo(Math.max(1,resumePosition));if(requested)play();else update();});
        video.setOnCompletionListener(mp->{requested=false;releaseFocus();controls.setVisibility(View.VISIBLE);update();});
        video.setOnErrorListener((mp,what,extra)->{requested=false;releaseFocus();prepared=false;center.setEnabled(false);toggle.setEnabled(false);Ui.toast(owner,"系统无法播放此视频");return true;});
        stage.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
        a.findViewById(R.id.viewerBottom).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
        a.findViewById(R.id.viewerToolbar).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->insets());
    }
    static TextView time(Activity a){TextView t=new TextView(a);t.setTextColor(Color.WHITE);t.setTextSize(12);t.setText("0:00");return t;}
    static String format(int millis){int s=Math.max(0,millis)/1000;return s>=3600?String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,s/60%60,s%60):String.format(Locale.ROOT,"%d:%02d",s/60,s%60);}
    void insets(){if(stage.getVisibility()!=View.VISIBLE)return;View top=owner.findViewById(R.id.viewerToolbar),bottom=owner.findViewById(R.id.viewerBottom);FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)stage.getLayoutParams();int t=top.getVisibility()==View.VISIBLE?top.getHeight():0,b=bottom.getVisibility()==View.VISIBLE?bottom.getHeight():0;if(p.topMargin!=t||p.bottomMargin!=b){p.topMargin=t;p.bottomMargin=b;stage.setLayoutParams(p);}}
    void bind(Models.MediaItem item,int position){releaseFocus();handler.removeCallbacks(tick);video.stopPlayback();prepared=started=requested=dragging=false;active=true;resumePosition=Math.max(0,position);stage.setVisibility(View.VISIBLE);video.setVisibility(View.VISIBLE);center.setEnabled(true);toggle.setEnabled(true);center.setVisibility(View.VISIBLE);controls.setVisibility(View.GONE);seek.setProgress(0);elapsed.setText(format(position));duration.setText("0:00");video.setVideoURI(Uri.parse(item.uri));insets();update();}
    void toggle(){if(!active)return;if(video.isPlaying()){pause();}else{requested=true;if(prepared)play();}}
    void play(){if(!active||!prepared)return;if(!focusHeld){focusHeld=audio.requestAudioFocus(focus)==android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED;if(!focusHeld){requested=false;Ui.toast(owner,"暂时无法播放声音，请稍后重试");return;}}started=true;requested=false;video.start();controls.setVisibility(View.VISIBLE);center.setVisibility(View.GONE);update();handler.removeCallbacks(tick);handler.postDelayed(tick,500);}
    void update(){boolean playing=prepared&&video.isPlaying();toggle.glyph(playing?"pause":"videoPlay",false);toggle.setContentDescription(playing?"暂停视频":"继续播放视频");center.setVisibility(started?View.GONE:View.VISIBLE);seek.setEnabled(prepared);if(prepared&&!dragging){int d=Math.max(0,video.getDuration()),p=Math.max(0,video.getCurrentPosition());seek.setProgress(d>0?(int)Math.min(1000,(long)p*1000/d):0);elapsed.setText(format(p));duration.setText(format(d));}}
    int position(){return prepared?Math.max(0,video.getCurrentPosition()):resumePosition;}
    void releaseFocus(){if(focusHeld){focusHeld=false;audio.abandonAudioFocusRequest(focus);}}
    void pause(){resumePosition=position();requested=false;if(prepared)video.pause();releaseFocus();handler.removeCallbacks(tick);if(started)controls.setVisibility(View.VISIBLE);update();}
    void hide(){pause();active=false;prepared=false;video.stopPlayback();stage.setVisibility(View.GONE);video.setVisibility(View.GONE);}
    void close(){hide();if(noisyRegistered){owner.unregisterReceiver(noisy);noisyRegistered=false;}handler.removeCallbacksAndMessages(null);}
}
