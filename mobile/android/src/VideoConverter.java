package cn.yaojin.camera;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.*;
import java.io.*;
import java.util.Collections;
import java.util.function.IntConsumer;

/** One export per picker thread. Start, progress and cancellation share that thread's looper. */
final class VideoConverter implements Transformer.Listener {
    private final CancellationSignal signal;
    private final File output;
    private final IntConsumer progress;
    private final ProgressHolder position=new ProgressHolder();
    private final Handler handler;
    private Transformer transformer;
    private VideoImport.Invalid failure;
    private boolean complete;

    VideoConverter(CancellationSignal signal,File output,IntConsumer progress) {
        this.signal=signal;
        this.output=output;
        this.progress=progress;
        Looper.prepare();
        handler=new Handler(Looper.myLooper());
    }
    void convert(Context context,File source) throws IOException,InterruptedException {
        try {
            signal.throwIfCanceled();
            progress.accept(-1);
            transformer=new Transformer.Builder(context.getApplicationContext())
                    .setLooper(handler.getLooper()).setUsePlatformDiagnostics(false)
                    .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setMaxDelayBetweenMuxerSamplesMs(30000).addListener(this).build();
            MediaItem media=new MediaItem.Builder().setUri(Uri.fromFile(source))
                    .setMimeType(MimeTypes.VIDEO_MP4).build();
            EditedMediaItem item=new EditedMediaItem.Builder(media).build();
            Composition movie=new Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(
                    Collections.singletonList(item)))
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build();
            transformer.start(movie,output.getAbsolutePath());
            handler.post(this::poll);
            Looper.loop();
            if(!complete) {
                signal.throwIfCanceled();
                Delivery.check();
                if(failure!=null) throw failure;
                throw unsupported();
            }
        } catch(OperationCanceledException e) { throw new InterruptedException(); }
        catch(RuntimeException e) {
            Log.w("LocalVideo","Cannot start video export",e);
            throw unsupported();
        } finally {
            if(transformer!=null && !complete) {
                try { transformer.cancel(); } catch(RuntimeException ignored) {}
            }
            handler.getLooper().quit();
        }
    }
    private void poll() {
        try {
            if(signal.isCanceled() || Thread.currentThread().isInterrupted()) {
                handler.getLooper().quit();
                return;
            }
            VideoImport.checkExport(output);
            if(transformer.getProgress(position)==Transformer.PROGRESS_STATE_AVAILABLE)
                progress.accept(Math.min(99,position.progress));
            handler.postDelayed(this::poll,250);
        } catch(VideoImport.Invalid e) {
            failure=e;
            handler.getLooper().quit();
        }
    }
    private VideoImport.Invalid unsupported() {
        return new VideoImport.Invalid("这台手机无法转换这条视频。可用剪辑工具导出 H.264 画面、AAC 声音的 MP4 后再选。");
    }
    @Override public void onCompleted(Composition movie,ExportResult result) {
        complete=true;
        handler.getLooper().quit();
    }
    @Override public void onError(Composition movie,ExportResult result,ExportException error) {
        Log.w("LocalVideo","Video export failed "+error.errorCode,error);
        try {
            VideoImport.checkExport(output);
            failure=error.errorCode==ExportException.ERROR_CODE_MUXING_TIMEOUT?
                    new VideoImport.Invalid("转换长时间没有进展，已停止。请稍后再试。"):unsupported();
        } catch(VideoImport.Invalid e) { failure=e; }
        handler.getLooper().quit();
    }
}
