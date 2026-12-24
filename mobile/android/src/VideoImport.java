package cn.yaojin.camera;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** A picked document is never the recording. Only a fully checked, private copy can replace a pick. */
final class VideoImport {
    static final String PICKED="picked";
    private static final long RESERVE=16L*1024*1024;
    static final class Invalid extends IOException {
        Invalid(String message){super(message);}
    }
    interface Progress { void update(long bytes,long total); }
    interface Inspector { void inspect(File video) throws IOException; }

    static void checkSize(long size,long space) throws Invalid {
        if(size>Delivery.LIMIT) throw new Invalid("视频超过 8 GB，请剪短后再选。");
        if(size>space-RESERVE) throw new Invalid("手机空间不足，请腾出至少一份视频大小的空间再试。");
    }

    // These are the formats accepted by the installed receiver's validate_video().
    static void checkTracks(String video,String audio,long durationUs) throws Invalid {
        if(video==null) throw new Invalid("找不到视频画面，请重新选择。");
        if(!"video/avc".equals(video))
            throw new Invalid("电脑需要 H.264 画面，请用兼容模式导出 H.264（AVC）视频再选。");
        if(audio==null) throw new Invalid("视频缺少声音轨道，请选一条带声音的视频。");
        if(!"audio/mp4a-latm".equals(audio))
            throw new Invalid("电脑需要 AAC 音轨，请导出带 AAC 声音的 MP4 再选。");
        if(durationUs<=0) throw new Invalid("无法读取视频时长，请检查视频是否完整。");
        if(durationUs>=86400000000L) throw new Invalid("请选择短于 24 小时的视频。");
    }

    /** Caller owns input and, on success, the returned staging file. Never use a provider's file name. */
    static File prepare(File dir,InputStream input,long length,Progress progress,Inspector inspector)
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
            try(DataInputStream in=new DataInputStream(new FileInputStream(stage))) {
                if(copied<12 || in.skipBytes(4)!=4 || in.readInt()!=0x66747970) // ftyp
                    throw new Invalid("视频格式不支持，请选择带声音的 MP4。");
            }
            inspector.inspect(stage);
            Delivery.check();
            success=true;
            return stage;
        } finally { if(!success) stage.delete(); }
    }

    static void accept(File stage,File picked) throws IOException {
        Files.move(stage.toPath(),picked.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
}
