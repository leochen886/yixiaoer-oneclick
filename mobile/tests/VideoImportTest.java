package cn.yaojin.camera;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** The picker may return a pipe, a truncated document or a misleading MIME type. */
public class VideoImportTest {
    interface Attempt { void run() throws Exception; }
    static void reject(String reason,Attempt action) throws Exception {
        try { action.run(); throw new AssertionError("expected "+reason); }
        catch(VideoImport.Invalid ex) { assert ex.getMessage().contains(reason):ex; }
    }
    static File original(File dir,InputStream in,long length,VideoImport.Progress progress,
                         VideoImport.Inspector inspector,VideoImport.Converter converter) throws Exception {
        return VideoImport.prepare(dir,in,length,progress,inspector,VideoQuality.HD,converter).file;
    }
    public static void main(String[] args) throws Exception {
        File dir=Files.createTempDirectory("pick").toFile();
        File recorded=new File(dir,"draft.mp4"), picked=new File(dir,"picked.mp4");
        byte[] old={1,2,3};
        Files.write(recorded.toPath(),old);
        Files.write(picked.toPath(),old);
        byte[] mp4=new byte[1024*1024+7];
        new Random(17).nextBytes(mp4);
        System.arraycopy(new byte[]{0,0,0,24,'f','t','y','p','i','s','o','m'},0,mp4,0,12);
        VideoImport.Progress noop=(bytes,total)->{};
        VideoImport.Tracks ready=new VideoImport.Tracks("video/avc","audio/mp4a-latm",12000000,12000000,1920,1080);
        VideoImport.Inspector ok=f->{assert Arrays.equals(mp4,Files.readAllBytes(f.toPath()));return ready;};
        VideoImport.Converter never=(source,out,video)->{throw new AssertionError("unexpected conversion");};
        VideoImport.checkSize(Delivery.LIMIT,Long.MAX_VALUE);
        reject("8 GB",()->VideoImport.checkSize(Delivery.LIMIT+1,Long.MAX_VALUE));
        reject("空间",()->VideoImport.checkSize(2000000000L,1000000000L));
        reject("空",()->original(dir,new ByteArrayInputStream(new byte[0]),-1,noop,ok,never));
        reject("MP4",()->original(dir,new ByteArrayInputStream(new byte[48]),48,noop,ok,never));
        reject("不完整",()->original(dir,new ByteArrayInputStream(mp4),mp4.length+1,noop,ok,never));
        reject("不完整",()->original(dir,new ByteArrayInputStream(mp4),mp4.length-1,noop,ok,never));
        reject("8 GB",()->original(dir,new ByteArrayInputStream(mp4),Delivery.LIMIT+1,noop,ok,never));
        reject("损坏",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,
                f->{throw new VideoImport.Invalid("损坏");},never));
        try {
            original(dir,new ByteArrayInputStream(mp4),-1,(n,t)->Thread.currentThread().interrupt(),ok,never);
            throw new AssertionError("cancelled import was accepted");
        } catch(InterruptedException expected) { Thread.interrupted(); }
        try {
            original(dir,new InputStream(){
                public int read() throws IOException {throw new IOException("offline");}
            },-1,noop,ok,never);
            throw new AssertionError();
        } catch(IOException e) { assert "offline".equals(e.getMessage()); }
        assert dir.list().length==2;
        assert Arrays.equals(old,Files.readAllBytes(recorded.toPath()));
        assert Arrays.equals(old,Files.readAllBytes(picked.toPath()));
        String aac="audio/mp4a-latm";
        VideoImport.Tracks phone=new VideoImport.Tracks("video/hevc",aac,12000000,12000000,1920,1080);
        assert ready.compatible() && !phone.compatible();
        assert !new VideoImport.Tracks("video/avc","audio/opus",1000000,1000000,1920,1080).compatible();
        reject("画面",()->new VideoImport.Tracks(null,aac,0,1000000,1920,1080).compatible());
        reject("声音",()->new VideoImport.Tracks("video/hevc",null,1000000,0,1920,1080).compatible());
        reject("时长",()->new VideoImport.Tracks("video/avc",aac,0,0,1920,1080).compatible());
        reject("24 小时",()->new VideoImport.Tracks("video/avc",aac,86400000000L,10,1920,1080).compatible());

        // The original is a private staging file. Reinspect the actual export before replacing it.
        byte[] encoded=Arrays.copyOf(mp4,500);
        VideoImport.Inspector inspect=f->f.length()==mp4.length?phone:ready;
        VideoImport.Converter encode=(source,out,video)->{
            assert video.video;
            assert source.length()==mp4.length && !source.equals(out) && !out.equals(picked);
            Files.write(out.toPath(),encoded);
        };
        File converted=original(dir,new ByteArrayInputStream(mp4),mp4.length,noop,inspect,encode);
        assert Arrays.equals(encoded,Files.readAllBytes(converted.toPath()));
        assert converted.delete();
        File audioOnly=original(dir,new ByteArrayInputStream(mp4),-1,noop,
                f->f.length()==mp4.length?new VideoImport.Tracks("video/avc","audio/mpeg",12000000,12000000,1920,1080):ready,
                (source,out,video)->{assert !video.video; Files.write(out.toPath(),encoded);});
        assert audioOnly.delete();
        reject("H.264",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,f->phone,encode));
        reject("时长",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,
                f->f.length()==mp4.length?phone:new VideoImport.Tracks("video/avc",aac,8000000,12000000,1920,1080),encode));
        reject("时长",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,
                f->f.length()==mp4.length?phone:new VideoImport.Tracks("video/avc",aac,12000000,3000000,1920,1080),encode));
        reject("MP4",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,inspect,
                (source,out,video)->Files.write(out.toPath(),new byte[24])));
        reject("空间",()->original(dir,new ByteArrayInputStream(mp4),-1,noop,inspect,
                (source,out,video)->{Files.write(out.toPath(),encoded); throw new VideoImport.Invalid("空间不足");}));
        try {
            original(dir,new ByteArrayInputStream(mp4),-1,noop,inspect,
                    (source,out,video)->{Files.write(out.toPath(),encoded); Thread.currentThread().interrupt();});
            throw new AssertionError("cancelled conversion was accepted");
        } catch(InterruptedException expected) { Thread.interrupted(); }
        assert dir.list().length==2;
        assert Arrays.equals(old,Files.readAllBytes(recorded.toPath()));
        assert Arrays.equals(old,Files.readAllBytes(picked.toPath()));

        // A provider may split the signature between reads and have no declared length.
        long[] progress={0};
        InputStream pipe=new ByteArrayInputStream(mp4){
            public int read(byte[] b,int off,int n){return super.read(b,off,Math.min(n,pos<12?2:8191));}
        };
        File staged=original(dir,pipe,-1,(n,total)->{
            assert total==-1 && n>progress[0] && n<=mp4.length;
            progress[0]=n;
        },ok,never);
        assert progress[0]==mp4.length;
        assert Arrays.equals(old,Files.readAllBytes(picked.toPath()));
        VideoImport.accept(staged,picked);
        assert !staged.exists() && dir.list().length==2;
        assert Arrays.equals(old,Files.readAllBytes(recorded.toPath()));
        assert Arrays.equals(mp4,Files.readAllBytes(picked.toPath()));

        // Two exports of one gallery file can have different bytes. Match the input and the PC.
        String original=Delivery.digest(picked), pcPin=Delivery.digest(recorded);
        String tag=VideoImport.sourceTag(picked,original);
        assert original.equals(VideoImport.readSource(picked,tag));
        assert VideoImport.readSource(recorded,tag).isEmpty();
        assert VideoImport.readSource(picked,"").isEmpty();
        assert VideoImport.sourceTag(picked,"malformed").isEmpty();
        JSONObject sent=new JSONObject().put("sourceSha",original).put("sourcePin",pcPin);
        assert VideoImport.sameUpload(sent,original,pcPin);
        assert !VideoImport.sameUpload(sent,pcPin,pcPin);
        assert !VideoImport.sameUpload(sent,original,original);
        assert !VideoImport.sameUpload(new JSONObject(),"","");
        // Before quick send, a compatible gallery file had only a wire checksum.
        // Choosing a smaller quality now must not publish that original twice.
        JSONObject legacy=new JSONObject().put("sha",original).put("received",true).put("finished",true);
        assert VideoImport.sameUpload(legacy,original,pcPin):"missing original-size receipt after switching quality";
        legacy.put("sourcePin",original);
        assert !VideoImport.sameUpload(legacy,original,pcPin);
        assert VideoImport.sameUpload(legacy,original,original);
        assert !VideoImport.sameUpload(legacy,"",original);
        sent.put("finished",true);
        assert !VideoImport.sameUpload(sent,original,pcPin);
        sent.put("paused",true);
        assert VideoImport.sameUpload(sent,original,pcPin);
        sent.remove("paused");
        sent.put("received",true).put("sha",pcPin);
        assert VideoImport.sameUpload(sent,original,pcPin);

        // Simulate the explicit Send action and resume using the ordinary outbox protocol.
        DeliveryTest.FakePC pc=new DeliveryTest.FakePC();
        JSONObject job=new JSONObject();
        pc.lost=true;
        try { Delivery.advance(picked,job,pc,(text,done)->{}); throw new AssertionError(); }
        catch(IOException e) { assert "reply lost".equals(e.getMessage()); }
        Delivery.advance(picked,job,pc,(text,done)->{});
        assert job.optBoolean("received") && Arrays.equals(mp4,pc.bytes.toByteArray());
        int puts=pc.puts;
        Delivery.advance(picked,new JSONObject(),pc,(text,done)->{});
        assert pc.puts==puts;
        File second=original(dir,new ByteArrayInputStream(mp4),mp4.length,noop,ok,never);
        assert second.delete() && picked.delete() && recorded.exists();
        System.out.println("Local video import, cancellation and delivery OK");
    }
}
