package cn.yaojin.camera;

import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** Playback only. Seeking never edits or trims the selected file. */
final class PreviewBar extends LinearLayout {
    private final VideoView video;
    private final SeekBar seek;
    private final TextView play,time;
    private boolean dragging,ready;
    private int duration,lastSecond=-1;

    PreviewBar(CameraActivity a,VideoView video) {
        super(a);
        this.video=video;
        setGravity(Gravity.CENTER_VERTICAL);
        setBackgroundColor(0xcb0d1116);
        play=new TextView(a);
        play.setTextColor(CameraActivity.GOLD);
        play.setTextSize(14);
        play.setGravity(Gravity.CENTER);
        a.fitText(play,1);
        play.setOnClickListener(v->toggle());
        addView(play,new LayoutParams(a.dp(58),-1));
        seek=new SeekBar(a);
        seek.setContentDescription("视频进度");
        seek.setThumbTintList(ColorStateList.valueOf(CameraActivity.GOLD));
        seek.setProgressTintList(ColorStateList.valueOf(CameraActivity.GOLD));
        seek.setPadding(a.dp(10),0,a.dp(10),0);
        addView(seek,new LayoutParams(0,-1,1));
        time=new TextView(a);
        time.setTextColor(CameraActivity.WHITE);
        time.setTextSize(12);
        time.setMaxWidth(a.dp(154));
        a.fitText(time,1);
        time.setPadding(a.dp(6),0,a.dp(12),0);
        addView(time,new LayoutParams(-2,-2));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { dragging=true; }
            public void onProgressChanged(SeekBar bar,int value,boolean user) {
                if(user) {
                    label(value);
                    if(!dragging && ready) video.seekTo(value);
                }
            }
            public void onStopTrackingTouch(SeekBar bar) {
                dragging=false;
                if(ready) video.seekTo(bar.getProgress());
            }
        });
        reset(0);
    }
    void reset(int millis) {
        ready=millis>0;
        duration=Math.max(millis,0);
        dragging=false;
        seek.setEnabled(ready);
        seek.setMax(duration);
        seek.setProgress(0);
        play.setEnabled(ready);
        play.setText("播放");
        lastSecond=-1;
        label(0);
    }
    void toggle() {
        if(!ready) return;
        if(video.isPlaying()) video.pause(); else video.start();
        tick();
    }
    void tick() {
        if(!ready || dragging) return;
        String action=video.isPlaying()?"暂停":"播放";
        if(!action.contentEquals(play.getText())) play.setText(action);
        int position=Math.max(video.getCurrentPosition(),0);
        if(position!=seek.getProgress()) seek.setProgress(position);
        label(position);
    }
    private void label(int ms) {
        if(lastSecond==ms/1000) return;
        lastSecond=ms/1000;
        time.setText(clock(ms)+" / "+clock(duration));
    }
    private static String clock(int ms) {
        int seconds=ms/1000;
        if(seconds<3600) return String.format(Locale.ROOT,"%02d:%02d",seconds/60,seconds%60);
        return String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }
}
