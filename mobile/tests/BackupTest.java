package cn.yaojin.camera;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

public class BackupTest {
    private static final char[] PASS="本地备份-2026".toCharArray();
    private static void reject(byte[] bytes,char[] key) throws Exception {
        File dir=Files.createTempDirectory("reject").toFile();
        try { BackupFile.read(new ByteArrayInputStream(bytes),key,dir); throw new AssertionError(); }
        catch(IOException | java.security.GeneralSecurityException ok) {}
    }
    public static void main(String[] args) throws Exception {
        File dir=Files.createTempDirectory("camera").toFile();
        String id="1798025000000";
        byte[] video=new byte[1500123];
        new Random(29).nextBytes(video);
        File clip=new File(dir,id+".mp4");
        Files.write(clip.toPath(),video);
        Files.write(new File(dir,"draft.mp4").toPath(),new byte[]{7,8,9});
        JSONObject original=new JSONObject().put("sha",Delivery.digest(clip)).put("finished",false);
        JSONObject data=new JSONObject().put("token","private-pairing-token")
            .put("jobs",new JSONObject().put(id,original).put("1700000000000",new JSONObject().put("finished",true)));
        ByteArrayOutputStream stream=new ByteArrayOutputStream();
        BackupFile.write(stream,PASS,data,dir);
        byte[] bytes=stream.toByteArray();
        assert !new String(bytes,StandardCharsets.ISO_8859_1).contains("private-pairing-token");
        File restored=Files.createTempDirectory("restore").toFile();
        JSONObject result=BackupFile.read(new ByteArrayInputStream(bytes),PASS,restored);
        assert result.getString("token").equals(data.getString("token"));
        assert result.getJSONObject("jobs").length()==2;
        assert Arrays.equals(video,Files.readAllBytes(new File(restored,id+".mp4").toPath()));
        assert Files.size(new File(restored,"draft.mp4").toPath())==3;
        assert !new File(restored,"picked.mp4").exists();
        // Existing backups have no selected video. New ones preserve both previews, never as jobs.
        Files.write(new File(dir,"picked.mp4").toPath(),new byte[]{4,5,6,7});
        String inputSha=Delivery.digest(new File(dir,"draft.mp4"));
        data.put(VideoImport.PICKED_SOURCE,inputSha);
        JSONObject quality=VideoInfo.imported(new VideoImport.Prepared(
                new File(dir,"picked.mp4"),20,true,480),VideoQuality.LITE,2300);
        data.put(VideoInfo.PICKED,quality);
        original.put("sourceSha",inputSha).put("video",VideoInfo.measured(720));
        Files.write(new File(dir,"video-pick-temp.part").toPath(),new byte[]{1});
        ByteArrayOutputStream withPick=new ByteArrayOutputStream();
        BackupFile.write(withPick,PASS,data,dir);
        File both=Files.createTempDirectory("both").toFile();
        JSONObject imported=BackupFile.read(new ByteArrayInputStream(withPick.toByteArray()),PASS,both);
        assert imported.getJSONArray("media").length()==3 && imported.getJSONObject("jobs").length()==2;
        assert imported.getString(VideoImport.PICKED_SOURCE).equals(inputSha);
        JSONObject info=imported.getJSONObject(VideoInfo.PICKED);
        assert info.getString("mode").equals("LITE") && info.getInt("shortSide")==480;
        assert VideoInfo.preview(info,4,0).contains("省 80%");
        assert imported.getJSONObject("jobs").getJSONObject(id).getJSONObject("video").getInt("shortSide")==720;
        assert imported.getJSONObject("jobs").getJSONObject(id).getString("sourceSha").equals(inputSha);
        assert Arrays.equals(Files.readAllBytes(new File(both,"picked.mp4").toPath()),new byte[]{4,5,6,7});
        assert Arrays.equals(Files.readAllBytes(new File(both,"draft.mp4").toPath()),new byte[]{7,8,9});
        assert both.list().length==3;
        reject(bytes,"not-correct".toCharArray());
        reject(Arrays.copyOf(bytes,bytes.length-1),PASS);
        reject(Arrays.copyOf(bytes,bytes.length+1),PASS);
        bytes[bytes.length-25]^=1;
        reject(bytes,PASS);
        for(String bad:new String[]{"../video","/boot",".","draft","picked","1/../bad","99999999999999999999999999"}) {
            try { BackupFile.ids(new JSONObject().put(bad,new JSONObject())); throw new AssertionError(); }
            catch(IOException expected) {}
        }
        System.out.println("Encrypted backup OK");
    }
}
