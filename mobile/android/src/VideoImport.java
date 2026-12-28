package cn.yaojin.camera;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.json.JSONObject;

/** A picked document is never the recording. Only a fully checked, private copy can replace a pick. */
final class VideoImport {
    static final String PICKED="picked";
    static final String PICKED_SOURCE="pickedSource";
    private static final long RESERVE=16L*1024*1024;
    static final class Invalid extends IOException {
        Invalid(String message){super(message);}
    }
    interface Progress { void update(long bytes,long total); }
    interface Inspector { Tracks inspect(File video) throws IOException; }
    interface Converter { void convert(File source,File output,Export plan) throws IOException,InterruptedException; }

    static final class Export {
        final boolean video;
        final int resizeTo,bitrate;
        Export(boolean video,int resizeTo,int bitrate) {
            this.video=video;
            this.resizeTo=resizeTo;
            this.bitrate=bitrate;
        }
    }
    static final class Prepared {
        final File file;
        final long originalBytes;
        final boolean converted;
        final int shortSide;
        Prepared(File file,long originalBytes,boolean converted,int shortSide) {
            this.file=file;
            this.originalBytes=originalBytes;
            this.converted=converted;
            this.shortSide=shortSide;
        }
    }

    static void checkSize(long size,long space) throws Invalid {
        if(size>Delivery.LIMIT) throw new Invalid("视频超过 8 GB，请剪短后再选。");
        if(size>space-RESERVE) throw new Invalid("手机空间不足，请腾出至少一份视频大小的空间再试。");
    }

    // A new encode can produce different bytes even for the exact same original.
    // Keep this local identity separate from the checksum the receiver verifies.
    static String sourceTag(File copy,String original) {
        if(!original.matches("[0-9a-f]{64}") || !copy.isFile()) return "";
        return original+":"+copy.length()+":"+copy.lastModified();
    }
    static String readSource(File copy,String tag) {
        if(tag.length()<65) return "";
        String original=tag.substring(0,64);
        return tag.equals(sourceTag(copy,original))?original:"";
    }
    static boolean sameUpload(JSONObject job,String original,String pin) {
        // Older unconverted MP4s only recorded the wire digest. A smaller re-encode
        // has a different digest on the PC, so catch that original here as well.
        return !original.isEmpty() && !pin.isEmpty()
                && original.equals(job.optString("sourceSha",job.optString("sha")))
                && pin.equals(job.optString("sourcePin",pin)) && (!job.optBoolean("finished")
                || job.optBoolean("received") || job.optBoolean("paused"));
    }

    static final class Tracks {
        final String video,audio;
        final long videoUs,audioUs;
        final int shortSide;
        Tracks(String video,String audio,long videoUs,long audioUs,int width,int height) {
            this.video=video; this.audio=audio;
            this.videoUs=videoUs; this.audioUs=audioUs;
            this.shortSide=Math.min(width,height);
        }
        // Missing media can't be repaired by changing the encoding. Never invent an audio track.
        boolean compatible() throws Invalid {
            if(video==null) throw new Invalid("找不到视频画面，请重新选择。");
            if(audio==null) throw new Invalid("视频缺少声音轨道，请选一条带声音的视频。");
            long durationUs=Math.max(videoUs,audioUs);
            if(durationUs<=0) throw new Invalid("无法读取视频时长，请检查视频是否完整。");
            if(durationUs>=86400000000L) throw new Invalid("请选择短于 24 小时的视频。");
            return "video/avc".equals(video) && "audio/mp4a-latm".equals(audio);
        }
        Export export(VideoQuality quality,long bytes) throws Invalid {
            boolean compatible=compatible();
            boolean compress=quality.worthEncoding(bytes,videoUs>0?videoUs:audioUs);
            boolean videoNeeded=compress || !"video/avc".equals(video);
            if(compatible && !compress) return null;
            boolean target=videoNeeded && quality!=VideoQuality.HD;
            return new Export(videoNeeded,target && shortSide>quality.side?quality.side:0,
                    target?quality.bitrate:0);
        }
        void verify(Tracks output) throws Invalid {
            if(!output.compatible()) throw new Invalid("手机未能生成 H.264 画面和 AAC 声音，请换一条视频。");
            if(changed(videoUs,output.videoUs) || changed(audioUs,output.audioUs))
                throw new Invalid("转换前后画面或声音时长不一致，请重新选择。");
        }
        // Allow for final frame duration and codec padding. Check each track, not just the longer one.
        private boolean changed(long before,long after) {
            return before>0 && (after<=0 || Math.abs(before-after)>Math.min(500000,Math.max(100000,before/5)));
        }
    }

    static void checkExport(File file) throws Invalid {
        if(file.length()>Delivery.LIMIT) throw new Invalid("转换后的视频超过 8 GB，请剪短后再选。");
        if(file.getParentFile().getUsableSpace()<RESERVE)
            throw new Invalid("手机空间不足，无法保存兼容副本。请腾出空间后重试。");
    }
    private static void checkContainer(File file) throws IOException {
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))) {
            if(file.length()<12 || in.skipBytes(4)!=4 || in.readInt()!=0x66747970) // ftyp
                throw new Invalid("视频格式不支持，请选择带声音的 MP4。");
        }
    }

    /** Caller owns input and, on success, the returned staging file. Never use a provider's file name. */
    static Prepared prepare(File dir,InputStream input,long length,Progress progress,Inspector inspector,
                            VideoQuality quality,Converter converter)
            throws IOException,InterruptedException {
        Delivery.check();
        long space=dir.getUsableSpace();
        checkSize(Math.max(length,0),space);
        File stage=File.createTempFile("video-pick-",".part",dir);
        boolean success=false;
        try {
            long copied=0;
            try(FileOutputStream out=new FileOutputStream(stage)) {
                byte[] buffer=new byte[256*1024];
                while(true) {
                    Delivery.check();
                    int count=input.read(buffer);
                    if(count<0) break;
                    if(count==0) throw new Invalid("视频读取中断，请重新选择。");
                    copied+=count;
                    checkSize(copied,space);
                    if(length>=0 && copied>length) throw new Invalid("视频不完整，请重新选择。");
                    out.write(buffer,0,count);
                    progress.update(copied,length);
                }
                if(copied==0) throw new Invalid("视频文件是空的，请重新选择。");
                if(length>=0 && copied!=length) throw new Invalid("视频不完整，请重新选择。");
                out.getFD().sync();
            }
            Delivery.check();
            checkContainer(stage);
            Tracks source=inspector.inspect(stage);
            Export plan=source.export(quality,copied);
            boolean converted=false;
            int shortSide=source.shortSide;
            if(plan!=null) {
                Delivery.check();
                File output=File.createTempFile("video-pick-",".part",dir);
                try {
                    checkExport(output);
                    converter.convert(stage,output,plan);
                    Delivery.check();
                    checkExport(output);
                    checkContainer(output);
                    Tracks actual=inspector.inspect(output);
                    source.verify(actual);
                    Delivery.check();
                    // A device may exceed the requested bitrate. Only a required
                    // format conversion can justify sending more than we started with.
                    if(output.length()<copied || !source.compatible()) {
                        accept(output,stage);
                        shortSide=actual.shortSide;
                        converted=true;
                    }
                } finally { output.delete(); }
            }
            Delivery.check();
            success=true;
            return new Prepared(stage,copied,converted,shortSide);
        } finally { if(!success) stage.delete(); }
    }

    static void accept(File stage,File picked) throws IOException {
        Files.move(stage.toPath(),picked.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
}
