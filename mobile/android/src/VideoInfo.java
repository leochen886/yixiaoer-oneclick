package cn.yaojin.camera;

import java.util.*;
import org.json.*;

/** Measurements for a preview and its receipt. Never infer the file size from the preset. */
final class VideoInfo {
    static final String PICKED="pickedVideoInfo";
    static JSONObject measured(int side) {
        JSONObject info=new JSONObject();
        try { if(side>0) info.put("shortSide",side); } catch(JSONException ignored) {}
        return info;
    }
    static JSONObject imported(VideoImport.Prepared file,VideoQuality mode,long elapsed) {
        JSONObject info=measured(file.shortSide);
        try {
            info.put("sourceBytes",file.originalBytes).put("preparedMs",elapsed)
                    .put("converted",file.converted).put("mode",mode.name());
        } catch(JSONException ignored) {}
        return info;
    }
    static String size(long bytes) {
        return String.format(Locale.ROOT,bytes<10000000?"%.2f MB":"%.1f MB",bytes/1e6);
    }
    static String time(long millis) {
        if(millis<100) return "不到 0.1 秒";
        if(millis<10000) return String.format(Locale.ROOT,"%.1f 秒",millis/1000d);
        long seconds=Math.round(millis/1000d);
        if(seconds<60) return seconds+" 秒";
        return seconds/60+" 分 "+seconds%60+" 秒";
    }
    static String savings(long before,long after) {
        if(before<=after || after<=0) return "";
        long pct=Math.min(99,Math.round(100d*(before-after)/before));
        return pct>0?"省 "+pct+"%":"";
    }
    static String preview(JSONObject info,long bytes,int previewSide) {
        int side=info.optInt("shortSide",previewSide);
        String result=(side>0?side+"P":"本地视频")+" · "+size(bytes);
        long before=info.optLong("sourceBytes");
        if(before<=0) return result+"\n本地预览";
        boolean converted=info.optBoolean("converted");
        String saved=savings(before,bytes);
        if(converted && !saved.isEmpty()) result+=" · "+saved;
        String kind=converted?"原 "+size(before):
                ("HD".equals(info.optString("mode"))?"原文件":"无需压缩，保留原文件");
        return result+"\n"+kind+" · 准备 "+time(info.optLong("preparedMs"));
    }
    static String details(JSONObject job) {
        JSONObject info=job.optJSONObject("video");
        List<String> parts=new ArrayList<>();
        if(info!=null) {
            int side=info.optInt("shortSide");
            long before=info.optLong("sourceBytes"), after=job.optLong("total");
            if(side>0) parts.add(side+"P");
            if(before>0) {
                if(info.optBoolean("converted")) {
                    parts.add("原 "+size(before));
                    String saved=savings(before,after);
                    if(!saved.isEmpty()) parts.add(saved);
                } else parts.add("原文件");
            }
            if(info.has("preparedMs")) parts.add("准备 "+time(info.optLong("preparedMs")));
        }
        long arrival=job.optLong("arrivalMs",-1);
        if(arrival>=0 && job.optBoolean("received")) parts.add("发送到收齐 "+time(arrival));
        return String.join(" · ",parts);
    }
}
