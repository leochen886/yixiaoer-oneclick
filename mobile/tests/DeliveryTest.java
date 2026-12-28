package cn.yaojin.camera;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

public class DeliveryTest {
    static class FakePC implements Delivery.Remote {
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int puts;
        boolean lost, published;
        String state="new";
        public JSONObject call(String method,String path,byte[] b,int size,long total,long offset) throws Exception {
            assert path.matches("/jobs/[a-f0-9]{64}");
            if("PUT".equals(method)) {
                assert offset==bytes.size();
                assert size<=Delivery.LARGE;
                if(puts++==0) assert size==Delivery.SMALL;
                bytes.write(b,0,size);
                state=bytes.size()==total?"queued":"uploading";
                if(lost) { lost=false; throw new IOException("reply lost"); }
            }
            return new JSONObject().put("state",published?"done":state).put("offset",bytes.size());
        }
    }
    public static void main(String[] args) throws Exception {
        byte[] sample=new byte[10*1024*1024+777];
        new Random(7).nextBytes(sample);
        File clip=File.createTempFile("clip",".mp4");
        try {
            Files.write(clip.toPath(),sample);
            FakePC pc=new FakePC();
            JSONObject job=new JSONObject().put("submittedAt",System.currentTimeMillis()-8000);
            Delivery.Progress save=(text,finished)->job.put("finished",finished);
            pc.lost=true;
            try { Delivery.advance(clip,job,pc,save); throw new AssertionError(); }
            catch(IOException e) { assert "reply lost".equals(e.getMessage()); }
            assert job.has("sha") && !job.optBoolean("finished");
            assert !job.has("arrivalMs"):"interrupted uploads are not finished";
            for(int i=0;i<4 && !job.optBoolean("received");i++) Delivery.advance(clip,job,pc,save);
            assert job.getBoolean("received") && !job.getBoolean("finished");
            long arrival=job.optLong("arrivalMs");
            assert arrival>=8000:"count until the first receipt, including retries";
            assert Arrays.equals(sample,pc.bytes.toByteArray());
            int sent=pc.puts;
            pc.published=true;
            job.put("submittedAt",System.currentTimeMillis()-120000);
            Delivery.advance(clip,job,pc,save);
            assert job.optLong("arrivalMs")==arrival:"publishing time must not change the upload time";
            assert job.getBoolean("finished") && pc.puts==sent;
            assert "done".equals(job.optString("state"));
            // A replaced PC must not silently republish an already delivered clip.
            FakePC reset=new FakePC();
            Delivery.advance(clip,job,reset,save);
            assert reset.puts==0 && job.getBoolean("finished");
            // The old PC might have a full part but no queue commit.
            JSONObject old=new JSONObject();
            pc.published=false;
            pc.state="uploading";
            Delivery.advance(clip,old,pc,(text,done)->{assert !done;});
            assert !old.optBoolean("received") && pc.puts==sent;
            // A hash mismatch on the PC requests a fresh upload, never a second publish.
            pc.bytes.reset();
            pc.puts=0;
            for(int i=0;i<4 && !"queued".equals(pc.state);i++) Delivery.advance(clip,job,pc,save);
            assert Arrays.equals(sample,pc.bytes.toByteArray());
            assert !job.optBoolean("finished");
            // Old desktop builds report an empty dashboard as a partial publication.
            Delivery.Remote unregistered=(method,path,body,size,total,offset)->{
                assert "GET".equals(method);
                return new JSONObject().put("state","partial").put("offset",sample.length)
                    .put("message","未全部发布，请查看麦田").put("results",new JSONArray()
                        .put(new JSONObject().put("platform","xhs").put("state","new")));
            };
            Delivery.advance(clip,job,unregistered,(text,done)->{
                assert done && text.contains("未登记") && !text.contains("查看麦田") : text;
            });
            System.out.println("Delivery OK");
        } finally { Files.deleteIfExists(clip.toPath()); }
    }
}
