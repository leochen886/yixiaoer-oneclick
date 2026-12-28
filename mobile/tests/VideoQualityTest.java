package cn.yaojin.camera;

import java.util.*;
import java.nio.file.*;
import java.io.*;
import org.json.*;

/** Settings are targets. A small input must never turn into a larger upload just to match a label. */
public class VideoQualityTest {
    private static int[] choose(VideoQuality q,int[]... sizes) {
        int[] best=null;
        double cost=Double.POSITIVE_INFINITY;
        for(int[] size:sizes) {
            double candidate=q.cameraScore(size[0],size[1]);
            if(candidate<cost) {best=size; cost=candidate;}
        }
        return best;
    }
    public static void main(String[] args) throws Exception {
        int[] full={1920,1080}, fast={1280,720}, small={854,480}, narrow={640,480};
        int[] tooBig={3840,2160}, tiny={320,180};
        assert VideoQuality.read("")==VideoQuality.FAST;
        assert VideoQuality.read("unknown")==VideoQuality.FAST;
        for(VideoQuality q:VideoQuality.values()) assert VideoQuality.read(q.name())==q;
        assert choose(VideoQuality.HD,tooBig,fast,full,small)==full;
        assert choose(VideoQuality.FAST,narrow,full,fast,small)==fast;
        assert choose(VideoQuality.LITE,narrow,fast,small,full)==small;
        assert choose(VideoQuality.LITE,tiny,narrow,fast,full)==fast:"retain wide framing on a camera without 480p";
        assert choose(VideoQuality.LITE,tooBig,narrow)==narrow;
        assert choose(VideoQuality.FAST,tooBig)==null;
        assert VideoQuality.HD.recordBitrate(1920)==8000000;
        assert VideoQuality.HD.recordBitrate(1280)==4800000;
        assert VideoQuality.FAST.recordBitrate(1280)==2500000;
        assert VideoQuality.LITE.recordBitrate(1280)==1200000;
        String aac="audio/mp4a-latm";
        VideoImport.Tracks wide=new VideoImport.Tracks("video/avc",aac,60000000,60000000,1920,1080);
        VideoImport.Tracks tall=new VideoImport.Tracks("video/avc",aac,60000000,60000000,1080,1920);
        VideoImport.Tracks low=new VideoImport.Tracks("video/avc",aac,60000000,60000000,360,640);
        VideoImport.Tracks hevc=new VideoImport.Tracks("video/hevc",aac,60000000,60000000,3840,2160);
        assert wide.export(VideoQuality.HD,61000000)==null;
        assert wide.export(VideoQuality.FAST,10000000)==null:"already small";
        assert tall.export(VideoQuality.FAST,20100000)==null:"tiny saving is not worth another encode";
        assert low.export(VideoQuality.LITE,9900000)==null;
        assert low.export(VideoQuality.FAST,61000000).resizeTo==0:"do not upscale";
        for(VideoImport.Tracks track:new VideoImport.Tracks[]{wide,tall,hevc}) {
            VideoImport.Export quick=track.export(VideoQuality.FAST,61000000);
            assert quick.video && quick.resizeTo==720 && quick.bitrate==2500000;
            VideoImport.Export lite=track.export(VideoQuality.LITE,61000000);
            assert lite.video && lite.resizeTo==480 && lite.bitrate==1200000;
        }
        assert hevc.export(VideoQuality.FAST,2000000).video:"even small HEVC needs AVC compatibility";
        assert hevc.export(VideoQuality.HD,61000000).resizeTo==0;
        assert !new VideoImport.Tracks("video/avc","audio/opus",60000000,60000000,720,1280)
                .export(VideoQuality.FAST,8000000).video;
        VideoImport.Tracks hd720=new VideoImport.Tracks("video/avc",aac,60000000,60000000,720,1280);
        assert hd720.export(VideoQuality.FAST,61000000).bitrate==2500000:"reduce bitrate at same dimensions";
        assert hd720.export(VideoQuality.FAST,61000000).resizeTo==0;
        // A document with unknown length can be copied and converted only once.
        File dir=Files.createTempDirectory("quality").toFile();
        byte[] input=new byte[1200000];
        System.arraycopy(new byte[]{0,0,0,24,'f','t','y','p','i','s','o','m'},0,input,0,12);
        VideoImport.Tracks source=new VideoImport.Tracks("video/avc",aac,1000000,1000000,1080,1920);
        VideoImport.Tracks output=new VideoImport.Tracks("video/avc",aac,1000000,1000000,720,1280);
        VideoImport.Inspector inspect=file->file.length()==input.length?source:output;
        for(int bytes:new int[]{310000,1450000}) {
            VideoImport.Prepared prepared=VideoImport.prepare(dir,new ByteArrayInputStream(input),-1,
                    (n,total)->{},inspect,VideoQuality.FAST,(file,out,plan)->{
                        assert plan.video && plan.resizeTo==720;
                        Files.write(out.toPath(),Arrays.copyOf(input,bytes));
                    });
            assert prepared.originalBytes==input.length;
            assert prepared.file.length()==Math.min(bytes,input.length);
            assert prepared.converted==(bytes<input.length);
            assert prepared.shortSide==(bytes<input.length?720:1080);
            JSONObject info=VideoInfo.imported(prepared,VideoQuality.FAST,3900);
            String description=VideoInfo.preview(info,prepared.file.length(),0);
            assert description.startsWith(prepared.shortSide+"P"):description;
            assert description.split("\n").length==2:description;
            assert description.contains("准备 3.9 秒"):description;
            assert description.contains("省 74%")==prepared.converted:description;
            assert info.getString("mode").equals("FAST") && info.getInt("shortSide")==prepared.shortSide;
            assert info.getLong("sourceBytes")==input.length;
            assert prepared.file.delete();
        }
        assert VideoInfo.size(991679).equals("0.99 MB");
        assert VideoInfo.size(1971339).equals("1.97 MB");
        assert VideoInfo.preview(new JSONObject(),1000000,1080).equals("1080P · 1.00 MB\n本地预览");
        assert !VideoInfo.preview(VideoInfo.imported(
                new VideoImport.Prepared(null,1234000,true,480),VideoQuality.LITE,500),1470000,0)
                .contains("省"):"a mandatory compatibility pass may produce a larger file";
        assert dir.list().length==0;
        System.out.println("Capture profiles, single-pass import and size guard OK");
    }
}
