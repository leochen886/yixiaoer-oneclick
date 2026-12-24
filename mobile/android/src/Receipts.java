package cn.yaojin.camera;

import java.util.*;
import org.json.*;

/** Reconcile a completed PC-side recovery without ever reopening the upload queue. */
final class Receipts {
    static boolean legacy(String message) {
        return "未全部发布，请查看麦田".equals(message) || "上次任务中断，请在麦田核对".equals(message);
    }

    static String display(JSONObject job, String message) {
        if(!legacy(message) || !"partial".equals(job.optString("state"))) return message;
        JSONArray rows=job.optJSONArray("results");
        if(rows==null || rows.length()==0) return message;
        for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);
            if(row==null || !"new".equals(row.optString("state"))) return message;
        }
        return "电脑已收片，麦田尚未登记。请检查电脑发布助手，无需重传";
    }

    static boolean eligible(JSONObject job) {
        String state=job.optString("state");
        return ("partial".equals(state) || "blocked".equals(state)) && job.optBoolean("received")
            && job.optBoolean("finished") && !job.optBoolean("paused")
            && job.optString("sha").matches("[0-9a-f]{64}") && job.optLong("total")>0
            && job.optLong("offset")==job.optLong("total") && job.optJSONArray("results")!=null
            && job.optJSONArray("results").length()>0;
    }

    // Only an exact match is allowed to make the original eligible for cleanup.
    static boolean refresh(JSONObject job, Delivery.Remote remote) throws Exception {
        if(!eligible(job)) return false;
        JSONObject reply=remote.call("GET","/jobs/"+job.getString("sha"),null,0,0,0);
        if(!"done".equals(reply.optString("state")) || reply.optLong("offset")!=job.getLong("total"))
            return false;
        JSONArray old=job.getJSONArray("results"), rows=reply.optJSONArray("results");
        if(rows==null || rows.length()!=old.length()) return false;
        Set<String> platforms=new HashSet<>();
        for(int i=0;i<old.length();i++) {
            String platform=old.getJSONObject(i).optString("platform");
            if(platform.isEmpty() || !platforms.add(platform)) return false;
        }
        for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.getJSONObject(i);
            if(!"published".equals(row.optString("state")) || !platforms.remove(row.optString("platform")))
                return false;
        }
        job.put("state","done").put("results",rows).put("updated",System.currentTimeMillis())
            .put("message",reply.optString("message","已发布到全部开启的平台"));
        return true;
    }
}
