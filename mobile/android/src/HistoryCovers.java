package cn.yaojin.camera;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.util.LruCache;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Decode only visible, app-owned copies. Never persist a thumbnail after leaving History. */
final class HistoryCovers {
    static final class Cover {
        Bitmap image;
        String duration="";
    }
    private final CameraActivity a;
    private final LruCache<String,Cover> cache=new LruCache<>(36);
    private final ExecutorService worker=Executors.newSingleThreadExecutor();

    HistoryCovers(CameraActivity a) { this.a=a; }

    Future<?> load(String id,Consumer<Cover> done) {
        Cover saved=cache.get(id);
        if(saved!=null) {
            done.accept(saved);
            return null;
        }
        if(worker.isShutdown()) return null;
        return worker.submit(()->{
            Cover result=cache.get(id);
            if(result==null) {
                result=decode(Transfer.file(a,id));
                if(Thread.currentThread().isInterrupted()) return;
                cache.put(id,result);
            }
            Cover cover=result;
            a.main.post(()->{ if(!worker.isShutdown()) done.accept(cover); });
        });
    }
    void close() {
        worker.shutdownNow();
        cache.evictAll();
    }

    private static Cover decode(File file) {
        Cover cover=new Cover();
        if(!file.isFile()) return cover;
        MediaMetadataRetriever reader=new MediaMetadataRetriever();
        try {
            reader.setDataSource(file.getPath());
            String value=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if(value!=null) {
                long s=Math.max(1,Long.parseLong(value)/1000);
                cover.duration=s<3600?String.format(Locale.ROOT,"%02d:%02d",s/60,s%60):
                        String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,s/60%60,s%60);
            }
            // A sync frame close to the beginning avoids decoding the entire movie.
            int mode=MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
            if(Build.VERSION.SDK_INT>=27) cover.image=reader.getScaledFrameAtTime(500000,mode,216,288);
            else {
                Bitmap full=reader.getFrameAtTime(500000,mode);
                if(full!=null) {
                    float scale=Math.min(216f/full.getWidth(),288f/full.getHeight());
                    cover.image=Bitmap.createScaledBitmap(full,Math.max(1,Math.round(full.getWidth()*scale)),
                            Math.max(1,Math.round(full.getHeight()*scale)),true);
                    if(full!=cover.image) full.recycle();
                }
            }
        } catch(RuntimeException ignored) {
            // Restored records may no longer have a playable copy.
        } finally {
            // release() also works on Android 8 and 9, before the AutoCloseable API.
            try { reader.release(); } catch(Exception ignored) {}
        }
        return cover;
    }
}
