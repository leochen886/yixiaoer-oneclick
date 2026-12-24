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
        VideoImport.Inspector ok=f->{assert Arrays.equals(mp4,Files.readAllBytes(f.toPath()));};
        VideoImport.checkSize(Delivery.LIMIT,Long.MAX_VALUE);
        reject("8 GB",()->VideoImport.checkSize(Delivery.LIMIT+1,Long.MAX_VALUE));
        reject("空间",()->VideoImport.checkSize(2000000000L,1000000000L));
        reject("空",()->VideoImport.prepare(dir,new ByteArrayInputStream(new byte[0]),-1,noop,ok));
        reject("MP4",()->VideoImport.prepare(dir,new ByteArrayInputStream(new byte[48]),48,noop,ok));
        reject("不完整",()->VideoImport.prepare(dir,new ByteArrayInputStream(mp4),mp4.length+1,noop,ok));
        reject("不完整",()->VideoImport.prepare(dir,new ByteArrayInputStream(mp4),mp4.length-1,noop,ok));
        reject("8 GB",()->VideoImport.prepare(dir,new ByteArrayInputStream(mp4),Delivery.LIMIT+1,noop,ok));
        reject("损坏",()->VideoImport.prepare(dir,new ByteArrayInputStream(mp4),-1,noop,
                f->{throw new VideoImport.Invalid("损坏");}));
        try {
            VideoImport.prepare(dir,new ByteArrayInputStream(mp4),-1,(n,t)->Thread.currentThread().interrupt(),ok);
            throw new AssertionError("cancelled import was accepted");
        } catch(InterruptedException expected) { Thread.interrupted(); }
        try {
            VideoImport.prepare(dir,new InputStream(){
                public int read() throws IOException {throw new IOException("offline");}
            },-1,noop,ok);
            throw new AssertionError();
        } catch(IOException e) { assert "offline".equals(e.getMessage()); }
        assert dir.list().length==2;
        assert Arrays.equals(old,Files.readAllBytes(recorded.toPath()));
        assert Arrays.equals(old,Files.readAllBytes(picked.toPath()));
        VideoImport.checkTracks("video/avc","audio/mp4a-latm",1000000);
        reject("画面",()->VideoImport.checkTracks(null,"audio/mp4a-latm",1000000));
        reject("H.264",()->VideoImport.checkTracks("video/hevc","audio/mp4a-latm",1000000));
        reject("声音",()->VideoImport.checkTracks("video/avc",null,1000000));
        reject("AAC",()->VideoImport.checkTracks("video/avc","audio/opus",1000000));
        reject("时长",()->VideoImport.checkTracks("video/avc","audio/mp4a-latm",0));
        reject("24 小时",()->VideoImport.checkTracks("video/avc","audio/mp4a-latm",86400000000L));

        // A provider may split the signature between reads and have no declared length.
        long[] progress={0};
        InputStream pipe=new ByteArrayInputStream(mp4){
            public int read(byte[] b,int off,int n){return super.read(b,off,Math.min(n,pos<12?2:8191));}
        };
        File staged=VideoImport.prepare(dir,pipe,-1,(n,total)->{
            assert total==-1 && n>progress[0] && n<=mp4.length;
            progress[0]=n;
        },ok);
        assert progress[0]==mp4.length;
        assert Arrays.equals(old,Files.readAllBytes(picked.toPath()));
        VideoImport.accept(staged,picked);
        assert !staged.exists() && dir.list().length==2;
        assert Arrays.equals(old,Files.readAllBytes(recorded.toPath()));
        assert Arrays.equals(mp4,Files.readAllBytes(picked.toPath()));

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
        File second=VideoImport.prepare(dir,new ByteArrayInputStream(mp4),mp4.length,noop,ok);
        assert second.delete() && picked.delete() && recorded.exists();
        System.out.println("Local video import, cancellation and delivery OK");
    }
}
