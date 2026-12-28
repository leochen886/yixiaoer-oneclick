package cn.yaojin.camera;

import java.net.URI;
import java.util.*;
import org.json.*;

/** A read-only presentation of one durable job. "Finished" can also mean failed or paused. */
final class HistoryItem {
    static final int ALL=0, ACTIVE=1, ATTENTION=2, DONE=3;
    final String id, status, summary, message, progressText, videoDetails;
    final int group, percent, published;
    final boolean paused, canResume, canClean, received, local;
    final long updated, total;
    final List<Platform> platforms=new ArrayList<>();

    static final class Platform {
        final String name, label, url;
        final boolean published, needsUser;

        Platform(JSONObject row) {
            String state=row.optString("state");
            published="published".equals(state);
            needsUser="awaiting_user".equals(state) || "failed".equals(state) || "error".equals(state);
            String title=row.optString("name");
            if(title.isEmpty()) title=row.optString("platform");
            name=title.isEmpty()?"未知平台":title;
            String text=row.optString("label");
            if(text.isEmpty()) {
                if(published) text="已发布";
                else if("awaiting_user".equals(state)) text="需要确认";
                else if(needsUser) text="发布失败";
                else text="待核对";
            }
            label=text;
            url=webLink(row.optString("url"));
        }
        private static String webLink(String value) {
            try {
                URI uri=URI.create(value);
                if("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost()!=null && uri.getUserInfo()==null)
                    return value;
            } catch(IllegalArgumentException ignored) {}
            return "";
        }
    }

    HistoryItem(String id,JSONObject job) {
        this.id=id;
        paused=job.optBoolean("paused");
        received=job.optBoolean("received");
        local=job.has("sourceSha");
        updated=job.optLong("updated");
        total=job.optLong("total");
        videoDetails=VideoInfo.details(job);
        String route=job.optString("route");
        boolean finished=job.optBoolean("finished");
        String state=job.optString("state");
        String raw=Receipts.display(job,job.optString("message",finished?"请核对发送结果":"等待传输"));
        JSONArray results=job.optJSONArray("results");
        List<String> names=new ArrayList<>(), waiting=new ArrayList<>();
        boolean manual=false;
        String reason="";
        if(results!=null) for(int i=0;i<results.length();i++) {
            JSONObject row=results.optJSONObject(i);
            Platform p=new Platform(row!=null?row:new JSONObject());
            platforms.add(p);
            names.add(p.name);
            if(!p.published) {
                waiting.add(p.name);
                reason=p.label;
            }
            manual|=p.needsUser;
        }
        published=names.size()-waiting.size();
        canClean=finished && !paused && "done".equals(state) && waiting.isEmpty();
        canResume=!finished && !paused && !received;
        long offset=Math.max(0,Math.min(total,job.optLong("offset")));
        percent=canResume && total>0 ? (int)(100.0*offset/total) : -1;
        int newline=raw.indexOf('\n');
        boolean disconnected=!finished && newline>=0;
        String networkHint=disconnected?raw.substring(newline+1):"";
        if(disconnected && canResume && percent>=0)
            message="已传 "+percent+"%，原片已保留\n"+networkHint;
        else message=raw;
        progressText=percent<0?"":String.format(Locale.ROOT,"%.2f / %.2f MB",offset/1e6,total/1e6)
                +(route.isEmpty()?"":" · "+route);
        String count=published+"/"+names.size()+" 已发布";
        if(paused) {
            group=ATTENTION;
            status="已暂停";
            summary="来自备份，等待你确认";
        } else if(canClean) {
            group=DONE;
            status=names.isEmpty()?"已发布":count;
            summary=names.isEmpty()?"全部平台已发布":String.join(" · ",names);
        } else if(finished || manual) {
            group=ATTENTION;
            status="需处理";
            if(message.contains("未登记")) summary=message;
            else if(waiting.size()==1) summary=waiting.get(0)+reason+" · "+count;
            else if(!waiting.isEmpty()) summary=String.join("、",waiting)+"待核对 · "+count;
            else summary=message;
        } else {
            group=ACTIVE;
            if(disconnected) status=received?"电脑已收齐":"等待连接";
            else if(received) status="checking".equals(state)?"待确认":"电脑处理中";
            else if(percent==100) status="等待确认";
            else status=percent>=0?"传输中 "+percent+"%":"准备中";
            if(disconnected) summary=received?"暂时查不到结果 · "+networkHint:networkHint;
            else if(percent>=0) summary=progressText;
            else summary=message;
        }
    }
}
