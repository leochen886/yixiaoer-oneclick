package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Single-document access. The gallery original never becomes a writable path or an upload job. */
final class LocalVideos {
    static final int CHOOSE=73;
    final File picked;
    private final CameraActivity a;
    private Read active;
    private AlertDialog errorDialog;
    private static boolean cleaned;

    LocalVideos(CameraActivity a) {
        this.a=a;
        picked=new File(a.getFilesDir(),VideoImport.PICKED+".mp4");
        // A process killed during copying cannot run its finally block. Never preview a partial copy.
        if(!cleaned) {
            cleaned=true;
            File[] abandoned=a.getFilesDir().listFiles((dir,name)->
                    name.startsWith("video-pick-") && name.endsWith(".part"));
            if(abandoned!=null) for(File item:abandoned) item.delete();
        }
    }

    void choose() {
        if(!a.resumed || a.busy || a.scanning || a.lens.recording()) return;
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { a.startActivityForResult(pick,CHOOSE); }
        catch(ActivityNotFoundException e) {
            try { a.startActivityForResult(pick.setAction(Intent.ACTION_GET_CONTENT),CHOOSE); }
            catch(ActivityNotFoundException missing) { a.toast("请先启用手机的系统文件管理器"); }
        }
    }

    void result(int result,Intent data) {
        if(result!=Activity.RESULT_OK || a.busy) return;
        Uri uri=data==null?null:data.getData();
        if(uri==null || !"content".equals(uri.getScheme())) {
            a.toast("请从手机里选择一个视频文件");
            return;
        }
        a.busy=true;
        active=new Read(uri);
        active.start();
    }
    void cancel() {
        if(errorDialog!=null) errorDialog.dismiss();
        Read read=active;
        if(read==null) return;
        active=null;
        read.dismiss();
        read.thread.interrupt();
        read.signal.cancel();
        a.busy=false;
        if(!a.isFinishing() && !a.isDestroyed()) a.open();
    }
    boolean showingError() {return errorDialog!=null;}
    String original() {
        return VideoImport.readSource(picked,Link.prefs(a).getString(VideoImport.PICKED_SOURCE,""));
    }
    boolean alreadySent() {
        return sentId()!=null;
    }
    String sentId() {
        String hash=original();
        if(hash.isEmpty()) return null;
        String pin=Link.prefs(a).getString("pin","");
        java.util.List<String> ids=Transfer.jobs(a);
        for(int i=ids.size()-1;i>=0;i--) {
            String id=ids.get(i);
            if(VideoImport.sameUpload(Transfer.read(a,id),hash,pin)) return id;
        }
        return null;
    }

    private final class Read implements Runnable {
        final Uri uri;
        final CancellationSignal signal=new CancellationSignal();
        final Thread thread=new Thread(this,"yaojin-local-video");
        final ProgressBar progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        final TextView message=new TextView(a);
        final AlertDialog dialog;
        long lastUpdate;
        String sourceHash="";

        Read(Uri uri) {
            this.uri=uri;
            LinearLayout panel=new LinearLayout(a);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setPadding(a.dp(22),a.dp(16),a.dp(22),0);
            message.setText("正在读取视频，尚未发送");
            message.setTextSize(14);
            panel.addView(message);
            progress.setIndeterminate(true);
            panel.addView(progress,new LinearLayout.LayoutParams(-1,a.dp(32)));
            dialog=new AlertDialog.Builder(a).setTitle("准备预览").setView(panel)
                    .setNegativeButton("取消",(d,i)->cancel()).setOnCancelListener(d->cancel()).create();
            dialog.setCanceledOnTouchOutside(false);
        }
        final Runnable show=this::showDialog;
        void showDialog() {
            if(active!=this || a.isDestroyed() || a.isFinishing()) return;
            dialog.show();
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        void start() {
            a.main.postDelayed(show,250);
            thread.start();
        }
        void dismiss() {
            a.main.removeCallbacks(show);
            if(dialog.isShowing()) dialog.dismiss();
        }
        void update(long bytes,long total) {
            long now=SystemClock.elapsedRealtime();
            if(now-lastUpdate<150 && bytes!=total) return;
            lastUpdate=now;
            a.main.post(()->{
                if(active!=this) return;
                if(total>0) {
                    progress.setIndeterminate(false);
                    progress.setProgress((int)(bytes*100/total));
                }
                message.setText(bytes==total?"正在检查视频格式…":total>0?
                        String.format(Locale.ROOT,"正在读取  %.1f / %.1f MB",bytes/1e6,total/1e6):
                        String.format(Locale.ROOT,"已读取  %.1f MB",bytes/1e6));
            });
        }
        void converting(int percent) {
            a.main.post(()->{
                if(active!=this) return;
                dialog.setTitle("正在转换视频");
                progress.setIndeterminate(percent<0);
                if(percent>=0) progress.setProgress(percent);
                message.setText((percent==-2?"正在尝试另一种转换方式…":
                        "正在准备兼容副本"+(percent<0?"…":"  "+percent+"%"))+
                        "\n相册原件不变，预览后再发送。");
            });
        }
        @Override public void run() {
            File stage=null;
            String failure=null;
            try(AssetFileDescriptor fd=a.getContentResolver().openAssetFileDescriptor(uri,"r",signal)) {
                if(fd==null) throw new IOException();
                try(InputStream input=fd.createInputStream()) {
                    MessageDigest hash=MessageDigest.getInstance("SHA-256");
                    VideoImport.Prepared prepared=VideoImport.prepare(a.getFilesDir(),new DigestInputStream(input,hash),
                            fd.getLength(),this::update,LocalVideos::inspect,
                            VideoQuality.read(Link.prefs(a).getString("quality","")),(source,output,plan)->
                                new VideoConverter(a,signal,output,this::converting).convert(source,plan));
                    stage=prepared.file;
                    // Match one original across all qualities, including an unchanged AVC file.
                    sourceHash=Link.hex(hash.digest());
                }
            } catch(VideoImport.Invalid e) { failure=e.getMessage(); }
            catch(InterruptedException | OperationCanceledException e) { failure="已取消读取。"; }
            catch(IOException | RuntimeException | NoSuchAlgorithmException e) {
                failure="无法完整读取这个视频。请确认视频已保存在手机上，并检查可用空间。";
            }
            File copy=stage;
            String error=failure;
            a.main.post(()->finish(copy,error));
        }
        void finish(File stage,String error) {
            try {
                if(active!=this || a.isDestroyed() || a.isFinishing()) return;
                active=null;
                dismiss();
                a.busy=false;
                if(error==null) {
                    try {
                        VideoImport.accept(stage,picked);
                        Link.prefs(a).edit().putString(VideoImport.PICKED_SOURCE,
                                VideoImport.sourceTag(picked,sourceHash)).apply();
                    }
                    catch(IOException e) { error="保存预览失败，请检查手机存储空间。"; }
                }
                a.refreshDraft();
                if(error!=null) {
                    if(!a.resumed) {a.toast(error);return;}
                    CharSequence previous=a.status.getText();
                    a.status.setText("本次选片未发送");
                    errorDialog=new AlertDialog.Builder(a).setTitle("未导入视频").setMessage(error)
                            .setNegativeButton("返回",null)
                            .setPositiveButton("重新选择",(d,i)->choose())
                            .setOnDismissListener(d->{
                                errorDialog=null;
                                if("本次选片未发送".contentEquals(a.status.getText())) a.status.setText(previous);
                            }).show();
                }
            } finally { if(stage!=null) stage.delete(); }
        }
    }

    static VideoImport.Tracks inspect(File file) throws IOException {
        MediaExtractor extractor=new MediaExtractor();
        String video=null,audio=null;
        long videoUs=0,audioUs=0;
        int width=0,height=0;
        try {
            extractor.setDataSource(file.getPath());
            for(int i=0;i<extractor.getTrackCount();i++) {
                MediaFormat track=extractor.getTrackFormat(i);
                String mime=track.getString(MediaFormat.KEY_MIME);
                if(mime==null) continue;
                long duration=track.containsKey(MediaFormat.KEY_DURATION)?track.getLong(MediaFormat.KEY_DURATION):0;
                if(video==null && mime.startsWith("video/")) {
                    video=mime;videoUs=duration;
                    if(track.containsKey(MediaFormat.KEY_WIDTH)) width=track.getInteger(MediaFormat.KEY_WIDTH);
                    if(track.containsKey(MediaFormat.KEY_HEIGHT)) height=track.getInteger(MediaFormat.KEY_HEIGHT);
                }
                if(audio==null && mime.startsWith("audio/")) {audio=mime;audioUs=duration;}
            }
        } catch(IOException | RuntimeException e) {
            throw new VideoImport.Invalid("无法识别视频，请选择完整的 MP4 文件。");
        } finally { extractor.release(); }
        return new VideoImport.Tracks(video,audio,videoUs,audioUs,width,height);
    }
}
