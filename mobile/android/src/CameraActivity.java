package cn.yaojin.camera;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public final class CameraActivity extends Activity implements TextureView.SurfaceTextureListener {
    static final int GOLD=0xffffd361, WHITE=0xffffffff, DIM=0xffa6b3bf, INK=0xff0d1116;
    final Lens lens=new Lens();
    final Handler main=new Handler(Looper.getMainLooper());
    File draft;
    LocalVideos local;
    PreviewBar playback;
    Updates updates;
    Backups backups;
    History openHistory;
    TextureView live;
    VideoView replay;
    FrameLayout preview, root;
    TextView title, status, record, action, flip, history, help, timer, logo, guide, subtitle, redo, choose, badge;
    TextView qualityButton,measurements;
    OrientationEventListener motion;
    long started;
    int angle,previewSide;
    boolean back, scanning, resumed, busy, reviewing, denied, fromLocal, playable;
    VideoQuality quality(){return VideoQuality.read(Link.prefs(this).getString("quality",""));}
    int dp(float d){return (int)(d*getResources().getDisplayMetrics().density+.5);}
    void toast(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
    GradientDrawable pill(int color,int radius){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }
    TextView label(FrameLayout parent,String value,int sp,int fg,int gravity,int w,int h,int x,int y){
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        FrameLayout.LayoutParams pos=new FrameLayout.LayoutParams(w<=0?w:dp(w),dp(h),gravity);
        if((gravity&Gravity.HORIZONTAL_GRAVITY_MASK)==Gravity.RIGHT)pos.rightMargin=dp(x);
        else pos.leftMargin=dp(x);
        if((gravity&Gravity.VERTICAL_GRAVITY_MASK)==Gravity.BOTTOM)pos.bottomMargin=dp(y);
        else pos.topMargin=dp(y);
        parent.addView(t,pos);
        return t;
    }
    void visible(View view,boolean b){view.setVisibility(b?View.VISIBLE:View.GONE);}
    // Fit short controls in a narrow window without cutting off enlarged system text.
    void fitText(TextView text,int lines){
        text.setMaxLines(lines);
        int max=(int)Math.ceil(text.getTextSize());
        if(max>dp(10))text.setAutoSizeTextTypeUniformWithConfiguration(dp(10),max,1,
                android.util.TypedValue.COMPLEX_UNIT_PX);
    }
    void button(TextView t,int bg,Runnable r){
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(pill(bg,30));
        t.setOnClickListener(v->r.run());
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        updates=new Updates(this);
        backups=new Backups(this);
        draft=new File(getFilesDir(),"draft.mp4");
        local=new LocalVideos(this);
        refreshDraft();
        root=new FrameLayout(this);
        root.setBackgroundColor(INK);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=30) getWindow().setDecorFitsSystemWindows(false);
        if(Build.VERSION.SDK_INT>=30) root.setOnApplyWindowInsetsListener((v,in)->{
            Insets s=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(s.left,s.top,s.right,s.bottom);return in;
        });
        preview=new FrameLayout(this);
        preview.setBackgroundColor(Color.BLACK);
        root.addView(preview,new FrameLayout.LayoutParams(1,1,Gravity.CENTER_HORIZONTAL|Gravity.TOP));
        root.addOnLayoutChangeListener((v,a,b,c,d,e,f,g,h)->fit());
        live=new TextureView(this);
        preview.addView(live);
        live.setSurfaceTextureListener(this);
        replay=new VideoView(this);
        preview.addView(replay,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        playback=new PreviewBar(this,replay);
        replay.setOnPreparedListener(mp->{
            mp.setLooping(false);
            mp.seekTo(1);
            previewSide=Math.min(mp.getVideoWidth(),mp.getVideoHeight());
            if(reviewing && !scanning) showSizes();
            if(fromLocal && !scanning) {
                playback.reset(mp.getDuration());
                localReady(mp.getDuration()>0);
            }
        });
        replay.setOnCompletionListener(mp->{
            mp.seekTo(1);
            if(fromLocal)playback.reset(mp.getDuration()); else help.setText("点击画面播放");
        });
        replay.setOnErrorListener((mp,w,e)->{
            if(fromLocal) {playback.reset(0);localReady(false);}
            else help.setText("原片无法播放，请重新录制");
            return true;
        });
        preview.setOnClickListener(v->{
            if(!reviewing || scanning)return;
            if(fromLocal){playback.toggle();return;}
            if(replay.isPlaying()){replay.pause();help.setText("点击画面继续播放");}
            else { replay.start();help.setText("点击画面暂停"); }
        });
        final int TL=Gravity.TOP|Gravity.LEFT,TR=Gravity.TOP|Gravity.RIGHT;
        final int TC=Gravity.TOP|Gravity.CENTER_HORIZONTAL,BC=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;
        logo=label(root,"设置",15,WHITE,TL,86,52,8,0);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setOnClickListener(v->settings());
        title=label(root,"前置  /  9:16",12,DIM,TC,126,52,0,0);
        choose=label(root,"本地上传",14,WHITE,TC,-2,42,0,5);
        choose.setPadding(dp(15),0,dp(15),0);
        if(dp(getResources().getConfiguration().screenWidthDp-196)>=choose.getPaint().measureText("本地上传")+dp(58)){
            android.graphics.drawable.Drawable gallery=getDrawable(android.R.drawable.ic_menu_gallery).mutate();
            gallery.setTint(GOLD);
            gallery.setBounds(0,0,dp(21),dp(21));
            choose.setCompoundDrawables(gallery,null,null,null);
            choose.setCompoundDrawablePadding(dp(6));
        }
        button(choose,0xff252e37,local::choose);
        badge=label(preview,"",12,WHITE,TL,-2,28,12,12);
        badge.setPadding(dp(10),0,dp(10),0);
        badge.setBackground(pill(0x990d1116,14));
        measurements=label(preview,"",13,WHITE,TL,-1,46,10,1);
        measurements.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);
        measurements.setLineSpacing(dp(2),1);
        ((FrameLayout.LayoutParams)measurements.getLayoutParams()).rightMargin=dp(112);
        fitText(measurements,2);
        qualityButton=label(preview,"",13,GOLD,TR,100,38,8,5);
        button(qualityButton,0xea18212a,this::chooseQuality);
        fitText(qualityButton,1);
        history=label(root,"发送记录",13,GOLD,TR,86,46,8,3);
        history.setOnClickListener(v->history());
        guide=label(preview,"─   标题区   ─",11,0xbbffffff,TC,-1,24,0,0);
        subtitle=label(preview,"─   字幕区   ─",11,0xbbffffff,TC,-1,24,0,0);
        for(TextView t:new TextView[]{guide,subtitle})t.setShadowLayer(4,0,1,Color.BLACK);
        help=label(preview,"",14,WHITE,BC,-1,42,0,0);
        help.setShadowLayer(6,0,1,Color.BLACK);
        preview.addView(playback,new FrameLayout.LayoutParams(-1,dp(48),BC));
        timer=label(preview,"●  00:00",15,WHITE,TC,112,34,0,12);
        timer.setBackground(pill(0xcebf3233,17));
        status=label(root,"",13,DIM,BC,-1,36,0,88);
        status.setPadding(dp(10),0,dp(10),0);
        fitText(status,2);
        status.setOnClickListener(v->{if(!lens.recording())history();});
        record=label(root,"",18,WHITE,BC,72,72,0,10);
        record.setOnClickListener(v->capture());
        flip=label(root,"切换镜头",14,WHITE,Gravity.BOTTOM|Gravity.LEFT,92,46,16,22);
        button(flip,0xff212930,()->{ back=!back;open(); });
        action=label(root,"连接电脑",14,GOLD,Gravity.BOTTOM|Gravity.RIGHT,92,46,16,22);
        button(action,0xff212930,()->{
            if(busy)return;
            if(scanning)cancelPair();
            else if(reviewing && Link.paired(this))submit();
            else pair();
        });
        redo=label(root,"重录",15,WHITE,Gravity.BOTTOM|Gravity.LEFT,102,48,22,22);
        for(TextView control:new TextView[]{choose,logo,history,action,redo,flip,badge})fitText(control,1);
        button(redo,0xff262d36,()->{
            if(busy)return;
            if(fromLocal){cancelLocal();return;}
            new AlertDialog.Builder(this)
                .setMessage("放弃这段还没发送的视频？")
                .setNegativeButton("保留",null).setPositiveButton("重录",(d,i)->{
                    replay.stopPlayback();
                    if(draft.exists() && !draft.delete()){toast("请检查手机存储空间");return;}
                    refreshDraft();
                }).show();
        });
        motion=new OrientationEventListener(this) {
            public void onOrientationChanged(int v) {
                if(v>=0 && !lens.recording())angle=((v+45)/90*90)%360;
            }
        };
        if(!permitted() && !reviewing){
            requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},7);
        } else if(permitted()) notifications();
        onNewIntent(getIntent());
    }
    void fit(){
        int usable=root.getHeight()-root.getPaddingTop()-root.getPaddingBottom()-dp(176);
        int width=root.getWidth()-root.getPaddingLeft()-root.getPaddingRight();
        if(usable<=0||width<=0)return;
        // A layout callback runs again whenever a child requests layout. Re-applying
        // unchanged dimensions in that callback forces continuous remeasurement.
        int maxChoose=Math.max(dp(80),width-dp(196));
        if(choose.getMaxWidth()!=maxChoose) choose.setMaxWidth(maxChoose);
        boolean picked=fromLocal&&!scanning;
        int w=picked?width:Math.min(width,usable*9/16);
        int h=picked?usable:w*16/9;
        int maxBadge=Math.max(dp(52),w-dp(reviewing?24:128));
        if(badge.getMaxWidth()!=maxBadge) badge.setMaxWidth(maxBadge);
        FrameLayout.LayoutParams box=(FrameLayout.LayoutParams)preview.getLayoutParams();
        int top=dp(52)+(usable-h)/2;
        if(box.width!=w || box.height!=h || box.topMargin!=top){
            box.width=w;box.height=h;box.topMargin=top;
            preview.setLayoutParams(box);
        }
        // Leave the whole picture visible, including subtitles at the bottom of a vertical clip.
        FrameLayout.LayoutParams video=(FrameLayout.LayoutParams)replay.getLayoutParams();
        int margin=picked?dp(48):0;
        if(video.topMargin!=margin || video.bottomMargin!=margin){
            video.topMargin=video.bottomMargin=margin;
            replay.setLayoutParams(video);
        }
        preview.setBackgroundColor(picked?INK:Color.BLACK);
        guide.setY(h*.13f-dp(12));
        subtitle.setY(h*.76f-dp(12));
    }
    @Override public void onNewIntent(Intent i){
        super.onNewIntent(i);
        if(i!=null && i.getBooleanExtra("history",false)){i.removeExtra("history");main.post(this::history);}
    }
    boolean hasCamera(){return checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED;}
    boolean permitted(){return hasCamera()&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;}
    void notifications(){
        if(Build.VERSION.SDK_INT>=33 && !Link.prefs(this).getBoolean("asked",false)) {
            Link.prefs(this).edit().putBoolean("asked",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},8);
        }
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code==9){
            if(hasCamera())startScan();
            else new AlertDialog.Builder(this).setTitle("扫码需要相机权限")
                .setMessage("连接电脑时需要扫配对码。选视频和预览都不需要相机或麦克风。")
                .setNegativeButton("返回",null).setPositiveButton("去设置",(d,i)->appSettings()).show();
        }
        if(code==7){
            denied=!permitted();
            if(!denied)notifications();
            open();
        }
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;motion.enable();
        open();
        Transfer.resume(this);
        Transfer.checkLatestReceipt(this);
        updates.check(false);
        ticker.run();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==LocalVideos.CHOOSE)local.result(result,data);
        else backups.result(request,result,data);
    }
    void settings(){
        if(scanning||lens.recording()||busy)return;
        long last=updates.prefs.getLong("backup",0);
        String backup="加密备份"+(last>0?"  ·  "+android.text.format.DateFormat.format("MM/dd HH:mm",last):"");
        new AlertDialog.Builder(this).setTitle(getTitle()+"  ·  "+updates.version)
                .setItems(new String[]{"检查更新  ·  GitHub",backup,"从备份恢复","电脑连接","同网直传",
                        "视频画质  ·  "+quality().label},(d,i)->{
                    if(i==0)updates.check(true);
                    if(i==1)backups.export(null);
                    if(i==2)backups.restore();
                    if(i==3)pair();
                    if(i==4)wifi();
                    if(i==5)chooseQuality();
                }).setNegativeButton("返回",null).show();
    }
    void chooseQuality(){
        if(!resumed||busy||scanning||lens.recording())return;
        if(replay.isPlaying()){
            replay.pause();
            if(!fromLocal)help.setText("点击画面继续播放");
        }
        new QualitySheet(this);
    }
    void applyQuality(VideoQuality mode){
        if(!resumed||busy||scanning||lens.recording())return;
        if(fromLocal){local.changeQuality(mode);return;}
        Link.prefs(this).edit().putString("quality",mode.name()).apply();
        if(reviewing){toast("下次使用"+mode.label+"，当前草稿不变");return;}
        open();
        int actual=lens.shortSide();
        if(actual>0 && actual!=mode.side)toast("本镜头使用 "+actual+"P 录制，保留"+mode.label+"档的码率");
    }
    void showSizes(){
        if(fromLocal) {
            measurements.setText(VideoInfo.preview(local.info(),local.picked.length(),previewSide));
        } else {
            badge.setText((previewSide>0?previewSide+"P":"录制草稿")+"  ·  "+VideoInfo.size(draft.length()));
        }
    }
    void showQuality(){
        VideoQuality mode=quality();
        int actual=lens.shortSide();
        String text=fromLocal?"切换画质":mode.label+" "+(actual>0?actual:mode.side)+"P";
        qualityButton.setText(text+" ▾");
        qualityButton.setContentDescription("视频画质，"+text);
    }
    void wifi(){
        EditText ip=new EditText(this);
        ip.setSingleLine();
        ip.setHint("留空自动发现电脑");
        ip.setText(Link.prefs(this).getString("wifi",""));
        ip.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        LinearLayout panel=new LinearLayout(this);
        panel.setPadding(dp(20),dp(10),dp(20),0);
        panel.addView(ip,new LinearLayout.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("同网直传")
            .setMessage("在电脑打开「同网直传」窗口，手机连到同一路由器的 Wi-Fi。自动发现失败时，在这里填电脑窗口里的地址。出门会自动改用 Tailscale。")
            .setView(panel).setPositiveButton("保存并检查",null).setNegativeButton("取消",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String host=ip.getText().toString().trim();
            if(!host.isEmpty()&&!Lan.valid(host)){ip.setError("请填电脑显示的局域网地址");return;}
            Link.prefs(this).edit().putString("wifi",host).apply();
            dialog.dismiss();
            if(Link.paired(this))checkComputer();
            else toast("请先扫码配对电脑");
        });
    }
    void checkComputer(){
        toast("正在检查电脑连接…");
        new Thread(()->{
            try {String text=Link.check(this);main.post(()->toast(text));}
            catch(Exception e){main.post(()->toast(Link.problem(this,e)));}
        },"yaojin-check").start();
    }
    @Override protected void onPause(){
        resumed=false;
        if(openHistory!=null) openHistory.pausePlayback();
        main.removeCallbacks(ticker);
        motion.disable();
        if(lens.recording())finishClip();
        lens.close();
        replay.stopPlayback();
        super.onPause();
    }
    @Override protected void onDestroy(){
        if(openHistory!=null) openHistory.close();
        local.cancel();
        lens.reader.shutdownNow();super.onDestroy();
    }
    public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){if(!lens.ready())open();}
    public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){}
    public void onSurfaceTextureUpdated(SurfaceTexture t){}
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t){
        if(lens.recording())finishClip();
        lens.close();return true;
    }
    private final Runnable ticker=new Runnable(){
        public void run(){
            if(!resumed)return;
            updates.offer();
            if(lens.recording()){
                long s=(SystemClock.elapsedRealtime()-started)/1000;
                timer.setText(String.format(Locale.ROOT,"●   %02d:%02d",s/60,s%60));
            } else if(!scanning && fromLocal) {
                playback.tick();
            } else if(!scanning && !reviewing && !busy && !local.showingError() && permitted() && lens.ready()){
                String info=Link.paired(CameraActivity.this)?
                    Transfer.latestMessage(CameraActivity.this):"首次使用请先连接电脑";
                if(!info.contentEquals(status.getText()))status.setText(info);
                if(!facing().contentEquals(badge.getText()))badge.setText(facing());
            }
            main.postDelayed(this,500);
        }
    };

    String facing(){return (back?"后置":"前置")+((angle%180==0)?"  /  竖屏":"  /  横屏");}
    void refreshDraft(){
        fromLocal=local.picked.length()>0;
        reviewing=fromLocal||draft.length()>0;
        open();
    }
    void cancelLocal(){
        if(!fromLocal||busy)return;
        replay.stopPlayback();
        if(local.picked.exists()&&!local.picked.delete())toast("无法清理预览副本，请检查手机存储空间");
        else local.forget();
        refreshDraft();
    }
    void localReady(boolean ready){
        playable=ready;
        action.setEnabled(ready);
        action.setAlpha(ready?1f:.45f);
        if(!ready)status.setText("手机无法播放这条视频，请重新选择");
    }
    void render(){
        boolean rec=lens.recording(), check=reviewing&&!scanning, paired=Link.paired(this);
        boolean picked=check&&fromLocal;
        boolean previous=picked && paired && !busy && local.alreadySent();
        fit();
        visible(choose,!rec&&!scanning);
        choose.setText(picked?"重新选择":"本地上传");
        visible(title,rec||scanning);
        visible(badge,!rec&&!scanning&&!picked);
        visible(measurements,picked);
        visible(qualityButton,!rec&&!scanning&&(!check||picked));
        previewSide=0;
        showQuality();
        if(check)showSizes();else badge.setText(facing());
        visible(playback,picked);
        playback.reset(0);
        visible(help,!picked);
        visible(live,!check);
        visible(replay,check);
        visible(guide,!check&&!scanning&&!rec);
        visible(subtitle,!check&&!scanning&&!rec);
        visible(timer,rec);
        visible(action,!rec);
        visible(redo,check);
        redo.setText(picked?"取消":"重录");
        visible(record,!check&&!scanning);
        visible(flip,!rec&&!check&&!scanning);
        visible(history,!rec&&!scanning);
        visible(logo,!rec&&!scanning);
        GradientDrawable fill=pill(rec?0xffff5959:GOLD,rec?19:36);
        fill.setStroke(dp(5),INK);
        GradientDrawable ring=pill(0x00000000,36);
        ring.setStroke(dp(2),rec?0xffff5959:WHITE);
        android.graphics.drawable.LayerDrawable bg=new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{fill,ring});
        int gap=rec?dp(13):dp(2);
        bg.setLayerInset(0,gap,gap,gap,gap);
        record.setBackground(bg);
        record.setContentDescription(rec?"停止录制":"开始录制");
        title.setText(scanning?"扫码配对":"录制中  ·  "+lens.shortSide()+"P");
        playable=false;
        action.setEnabled(!picked);
        action.setAlpha(picked?.45f:1f);
        action.setText(scanning?"取消":previous?"查看记录":check?(paired?"发送":"连接电脑"):paired?"电脑连接":"连接电脑");
        action.setBackground(pill(check?GOLD:0xff212930,26));
        action.setTextColor(check?INK:GOLD);
        FrameLayout.LayoutParams param=(FrameLayout.LayoutParams)action.getLayoutParams();
        param.width=dp(check?145:92);
        action.setLayoutParams(param);
        help.setText(scanning?"对准电脑接收端上的配对码":check?"点击画面播放":"");
        status.setText(scanning?"请保持两端 Tailscale 已连接":previous?"这条视频已有发送记录，不用重复发送":check?
                (paired?"发送后自动发布到麦田已开启的平台":"先配对，原片会保留在手机上"):
                rec?"再次点击停止录制":"");
        preview.setKeepScreenOn(rec||scanning);
    }
    void open(){
        if(!resumed||lens.recording())return;
        lens.close();
        render();
        if(busy)return;
        if(reviewing&&!scanning){replay.setVideoPath((fromLocal?local.picked:draft).getPath());return;}
        if(scanning ? !hasCamera() : !permitted()){
            if(scanning){scanning=false;open();return;}
            status.setText("录制需要相机和麦克风权限，也可点「本地上传」");return;
        }
        if(!live.isAvailable())return;
        try{
            lens.open(live,scanning||back,quality(),scanning?this::code:null,()->{
                if(lens.recording())finishClip();else lens.close();
                toast("相机被占用，请稍后重试");
            });
            showQuality();
        }catch(Exception ex){
            lens.close();status.setText("相机暂不可用，点录制键重试");
        }
    }
    void capture(){
        if(busy||reviewing||scanning)return;
        if(lens.recording()){finishClip();return;}
        if(!permitted()){
            if(denied)appSettings();
            else requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO},7);
            return;
        }
        if(!lens.ready()){open();if(!lens.ready())return;}
        if(getFilesDir().getUsableSpace()<100*1024*1024){toast("手机存储空间不足");return;}
        try {
            lens.start(draft,angle,this::finishClip);
            started=SystemClock.elapsedRealtime();
            timer.setText("●   00:00");
            render();
        }catch(Exception error){
            toast("录制失败，请检查摄像头、麦克风和存储空间");
            open();
        }
    }
    void finishClip(){
        if(!lens.recording())return;
        reviewing=lens.finish()&&draft.length()>0;
        if(!reviewing){draft.delete();toast("录制未完成，请再录一次");}
        open();
    }
    void submit(){
        if(scanning||!reviewing||busy||(fromLocal&&!playable))return;
        if(fromLocal) {
            String sent=local.sentId();
            if(sent!=null) { showHistory(null,sent); return; }
        }
        action.cancelPendingInputEvents();
        replay.stopPlayback();
        boolean keepRecording=fromLocal&&draft.length()>0;
        JSONObject info=fromLocal?local.info():VideoInfo.measured(previewSide);
        if(!Transfer.submit(this,fromLocal?local.picked:draft,fromLocal?local.original():"",info)){
            toast("无法加入队列，原片已保留");open();return;
        }
        if(fromLocal)local.forget();
        toast(keepRecording?"本地视频已加入队列，录制草稿仍保留":"原片已保留，点「发送记录」看实时进度");
        if(keepRecording){
            // Taps can already be queued on the activity while the dialog is opening.
            // Only expose a different clip to submit() after the user leaves the receipt.
            busy=true;
            reviewing=fromLocal=false;
            action.setEnabled(false);
            showHistory(()->{busy=false;refreshDraft();},null);
        } else refreshDraft();
    }
    void pair(){
        if(Link.paired(this)){
            new AlertDialog.Builder(this).setTitle("已配对电脑")
                .setMessage(Link.prefs(this).getString("host","")+"\n\n请保持电脑接收端开启。在家可用同网直传，出门请连接 Tailscale。")
                .setPositiveButton("检查连接",(d,i)->checkComputer())
                .setNeutralButton("重新扫码",(d,i)->startScan()).setNegativeButton("返回",null).show();
        } else startScan();
    }
    void appSettings(){
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:"+getPackageName())));
    }
    void startScan(){
        if(!hasCamera()){requestPermissions(new String[]{Manifest.permission.CAMERA},9);return;}
        replay.stopPlayback();scanning=true;open();
    }
    void cancelPair(){if(!busy){scanning=false;open();}}
    void code(String value){
        if(busy||!scanning||!resumed)return;
        busy=true;lens.close();help.setText("已识别，正在连接电脑…");
        new Thread(()->{
            try{
                Link.pair(this,value);
                main.post(()->{
                    busy=false;scanning=false;
                    if(resumed){
                        toast("配对成功");
                        Transfer.resume(this);
                        open();
                    }
                });
            }catch(Exception e){
                main.post(()->{
                    busy=false;scanning=false;
                    open();toast(e instanceof Link.Rejected?e.getMessage():"连接失败，请检查 Tailscale 并重新扫码");
                });
            }
        },"yaojin-pair").start();
    }
    void history(){
        if(lens.recording()||scanning||busy||isFinishing())return;
        showHistory(null,null);
    }
    private void showHistory(Runnable onReturn,String focus){
        if(openHistory!=null)return;
        if(replay.isPlaying())replay.pause();
        openHistory=new History(this,onReturn,focus);
    }
    @Override public void onBackPressed(){
        if(scanning)cancelPair();
        else if(lens.recording())finishClip();
        else if(busy)local.cancel();
        else if(fromLocal)cancelLocal();
        else super.onBackPressed();
    }
}
