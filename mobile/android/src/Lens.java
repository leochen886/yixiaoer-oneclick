package cn.yaojin.camera;

import android.graphics.*;
import android.hardware.Camera;
import android.media.*;
import android.os.*;
import android.view.TextureView;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** A single preview session. Camera1 is used for its direct MediaRecorder and NV21 callbacks. */
@SuppressWarnings("deprecation")
final class Lens {
    private Camera cam;
    private Camera.CameraInfo info;
    private Camera.Size video;
    private VideoQuality quality;
    private MediaRecorder recorder;
    private long lastScan;
    private volatile boolean reading;
    final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());

    boolean recording(){ return recorder!=null; }
    boolean ready(){ return cam!=null; }

    int shortSide(){return cam!=null && video!=null?video.height:0;}

    private static Camera.Size size(List<Camera.Size> choices,VideoQuality quality) throws IOException {
        Camera.Size best=null;
        double score=Double.POSITIVE_INFINITY;
        for(Camera.Size s: choices) {
            double diff=quality.cameraScore(s.width,s.height);
            if (diff<score) { score=diff; best=s; }
        }
        if(best==null) throw new IOException("相机没有合适的分辨率");
        return best;
    }
    void open(TextureView view,boolean back,VideoQuality quality,Consumer<String> scan,Runnable failed) throws IOException {
        close();
        this.quality=quality;
        info=new Camera.CameraInfo();
        int id=0;
        for(;id<Camera.getNumberOfCameras();id++){
            Camera.getCameraInfo(id, info);
            if(info.facing==(back?Camera.CameraInfo.CAMERA_FACING_BACK:Camera.CameraInfo.CAMERA_FACING_FRONT))break;
        }
        if(id==Camera.getNumberOfCameras())throw new IOException("未找到摄像头");
        cam=Camera.open(id);
        cam.setErrorCallback((e,c)->ui.post(()->{if(c==cam)failed.run();}));
        Camera.Parameters params=cam.getParameters();
        List<Camera.Size> sizes=params.getSupportedVideoSizes();
        Camera.Size preview=size(params.getSupportedPreviewSizes(),VideoQuality.FAST);
        video=size(sizes==null?params.getSupportedPreviewSizes():sizes,quality);
        if(sizes==null && scan==null)preview=video;
        params.setPreviewSize(preview.width, preview.height);
        List<String> focus=params.getSupportedFocusModes();
        String mode=scan==null?Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO:Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE;
        if(focus!=null && focus.contains(mode))params.setFocusMode(mode);
        params.setPreviewFormat(ImageFormat.NV21);
        params.setRecordingHint(scan==null);
        cam.setParameters(params);
        cam.setDisplayOrientation(back?info.orientation:(360-info.orientation)%360);
        view.getSurfaceTexture().setDefaultBufferSize(preview.width,preview.height);
        cam.setPreviewTexture(view.getSurfaceTexture());
        if(scan!=null)cam.setPreviewCallback((buf,c)->{
            if(reading || SystemClock.elapsedRealtime()-lastScan<250 || reader.isShutdown())return;
            lastScan=SystemClock.elapsedRealtime();
            reading=true;
            Camera.Size dim=c.getParameters().getPreviewSize();
            reader.execute(()->{
                try{
                    PlanarYUVLuminanceSource luminance=new PlanarYUVLuminanceSource(buf,dim.width,dim.height,0,0,dim.width,dim.height,false);
                    String message=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luminance))).getText();
                    if(message.startsWith("YJ1|"))ui.post(()->{if(c==cam)scan.accept(message);});
                }catch(ReaderException ignored){}finally{reading=false;}
            });
        });
        cam.startPreview();
    }
    void start(File output,int degrees,Runnable end) throws IOException {
        if(cam==null || recording())throw new IOException("相机未就绪");
        MediaRecorder r=new MediaRecorder();
        cam.unlock();
        try {
            r.setCamera(cam);
            r.setAudioSource(MediaRecorder.AudioSource.MIC);
            r.setVideoSource(MediaRecorder.VideoSource.CAMERA);
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            r.setVideoSize(video.width,video.height);
            r.setVideoFrameRate(30);
            r.setVideoEncodingBitRate(quality.recordBitrate(video.width));
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            r.setAudioChannels(1);
            r.setAudioEncodingBitRate(VideoQuality.AUDIO_BITRATE);
            r.setAudioSamplingRate(44100);
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            boolean front=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT;
            r.setOrientationHint((info.orientation+(front?-degrees:degrees)+360)%360);
            r.setOutputFile(output.getAbsolutePath());
            r.setMaxFileSize(4000000000L);
            r.setOnInfoListener((m,what,extra)->{
                if(what==MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)
                    ui.post(()->{if(m==recorder)end.run();});
            });
            r.setOnErrorListener((m,w,e)->ui.post(()->{if(m==recorder)end.run();}));
            r.prepare();
            r.start();
            recorder=r;
        } catch(IOException|RuntimeException e){
            r.release();
            close();
            throw e;
        }
    }
    boolean finish(){
        MediaRecorder r=recorder;
        recorder=null;
        if(r==null)return false;
        try{ r.stop(); return true; }
        catch(RuntimeException e){ return false; }
        finally{ r.release(); close(); }
    }
    void close(){
        if(cam!=null){
            Camera old=cam;
            cam=null;
            try{old.setPreviewCallback(null);old.stopPreview();}catch(RuntimeException ignored){}
            old.release();
        }
    }
}
