package cn.yaojin.camera;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Clock;
import androidx.media3.effect.Presentation;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.transformer.*;
import java.io.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.IntConsumer;

/** One export per picker thread. Start, progress and cancellation share that thread's looper. */
final class VideoConverter implements Transformer.Listener {
    private final CancellationSignal signal;
    private final File output;
    private final IntConsumer progress;
    private final ProgressHolder position=new ProgressHolder();
    private final Handler handler;
    private final Runnable tick=this::poll;
    private final Context context;
    private MediaItem media;
    private Transformer transformer;
    private VideoImport.Invalid failure;
    private boolean complete,retried;
    private VideoImport.Export plan;

    VideoConverter(Context context,CancellationSignal signal,File output,IntConsumer progress) {
        this.context=context.getApplicationContext();
        this.signal=signal;
        this.output=output;
        this.progress=progress;
        Looper.prepare();
        handler=new Handler(Looper.myLooper());
    }
    private Transformer create(String failedDecoder) {
        DefaultDecoderFactory.Builder decoders=new DefaultDecoderFactory.Builder(context)
                .setEnableDecoderFallback(true);
        if(failedDecoder!=null) decoders.setMediaCodecSelector((mime,secure,tunneling)->{
            ArrayList<MediaCodecInfo> choices=new ArrayList<>(
                    MediaCodecSelector.DEFAULT.getDecoderInfos(mime,secure,tunneling));
            choices.removeIf(codec->failedDecoder.equals(codec.name));
            return choices;
        });
        Transformer.Builder builder=new Transformer.Builder(context)
                .setAssetLoaderFactory(new ExoPlayerAssetLoader.Factory(context,decoders.build(),Clock.DEFAULT))
                // Both the preview and the PC open complete files. Don't send 400 KB
                // of reserved space for progressive playback with every short clip.
                .setMuxerFactory(new InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(false))
                .setLooper(handler.getLooper()).setUsePlatformDiagnostics(false)
                .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setMaxDelayBetweenMuxerSamplesMs(30000).addListener(this);
        if(plan.bitrate>0) {
            // Also forces re-encoding of large AVC clips already at the target dimensions.
            VideoEncoderSettings settings=new VideoEncoderSettings.Builder().setBitrate(plan.bitrate).build();
            builder.setEncoderFactory(new DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(settings).setEnableFallback(true).build());
        }
        return builder.build();
    }
    private void start(String failedDecoder) {
        signal.throwIfCanceled();
        progress.accept(failedDecoder==null?-1:-2);
        transformer=create(failedDecoder);
        if(plan.video) {
            // An export callback includes internal effects. Always rebuild from the input on retry.
            EditedMediaItem.Builder item=new EditedMediaItem.Builder(media);
            if(plan.resizeTo>0) {
                Presentation size=Presentation.createForShortSide(plan.resizeTo).copyWithUnsetSideRoundedTo(2);
                item.setEffects(new Effects(Collections.emptyList(),Collections.singletonList(size)));
            }
            Composition movie=new Composition.Builder(EditedMediaItemSequence.withAudioAndVideoFrom(
                    Collections.singletonList(item.build())))
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build();
            transformer.start(movie,output.getAbsolutePath());
        } else {
            // Requesting tone mapping would needlessly re-encode the H.264 picture.
            transformer.start(media,output.getAbsolutePath());
        }
        handler.post(tick);
    }
    void convert(File source,VideoImport.Export plan) throws IOException,InterruptedException {
        try {
            this.plan=plan;
            media=new MediaItem.Builder().setUri(Uri.fromFile(source))
                    .setMimeType(MimeTypes.VIDEO_MP4).build();
            start(null);
            Looper.loop();
            if(!complete) {
                signal.throwIfCanceled();
                Delivery.check();
                if(failure!=null) throw failure;
                throw unsupported();
            }
        } catch(OperationCanceledException e) { throw new InterruptedException(); }
        catch(RuntimeException e) {
            Log.w("LocalVideo","Export interrupted by "+e.getClass().getSimpleName());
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
            handler.postDelayed(tick,250);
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
        Log.w("LocalVideo","Export failed "+error.errorCode);
        try {
            VideoImport.checkExport(output);
            // Some devices advertise Main 10 support and then fail on the first decoded frame.
            // Initialization fallback cannot cover this. Retry once without that codec.
            ExportException.CodecInfo codec=error.codecInfo;
            if(!retried && error.errorCode==ExportException.ERROR_CODE_DECODING_FAILED &&
                    codec!=null && codec.isVideo && codec.isDecoder && codec.name!=null) {
                retried=true;
                handler.removeCallbacks(tick);
                handler.post(()->start(codec.name));
                return;
            }
            failure=error.errorCode==ExportException.ERROR_CODE_MUXING_TIMEOUT?
                    new VideoImport.Invalid("转换长时间没有进展，已停止。请稍后再试。"):unsupported();
        } catch(VideoImport.Invalid e) { failure=e; }
        handler.getLooper().quit();
    }
}
