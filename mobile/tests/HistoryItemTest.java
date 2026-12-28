package cn.yaojin.camera;

import org.json.*;

public final class HistoryItemTest {
    static JSONObject job(String state,boolean finished) throws Exception {
        return new JSONObject().put("state",state).put("finished",finished).put("total",6000000)
                .put("offset",2500000).put("received",!"uploading".equals(state));
    }
    static JSONObject row(String name,String state) throws Exception {
        return new JSONObject().put("name",name).put("state",state);
    }
    static HistoryItem item(JSONObject job) { return new HistoryItem("1234",job); }
    public static void main(String[] args) throws Exception {
        JSONObject sending=job("uploading",false);
        HistoryItem h=item(sending);
        assert h.group==HistoryItem.ACTIVE && h.percent==41 && h.canResume;
        assert !h.canClean && h.summary.contains("2.50") && h.summary.contains("6.00");
        assert h.videoDetails.isEmpty():"no invented metrics on legacy records";
        JSONObject compact=job("done",true).put("sourceSha","aaa").put("arrivalMs",79500)
                .put("video",new JSONObject().put("shortSide",720).put("sourceBytes",24000000)
                        .put("preparedMs",3900).put("converted",true));
        h=item(compact);
        assert h.videoDetails.contains("720P") && h.videoDetails.contains("75%"):h.videoDetails;
        assert h.videoDetails.contains("1 分 20 秒") && h.videoDetails.contains("3.9 秒"):h.videoDetails;
        assert h.videoDetails.contains("24.0 MB");
        compact.getJSONObject("video").put("sourceBytes",3000000);
        assert !item(compact).videoDetails.contains("%"):"compatibility conversion can be larger";
        assert !item(compact.put("arrivalMs",-10)).videoDetails.contains("收齐");
        assert item(job("done",true).put("video",new JSONObject().put("shortSide",480)))
                .videoDetails.contains("480P");
        assert item(sending.put("offset",6000000)).status.contains("确认");
        h=item(sending.put("offset",6123456).put("message","已传 102%，原片已保留\n手机没有网络"));
        assert h.status.contains("连接") && h.percent==100 && !h.message.contains("102%");
        assert h.progressText.contains("6.00 / 6.00") && h.summary.equals("手机没有网络");
        h=item(job("checking",false).put("message","电脑已收齐，暂时查不到结果\n手机没有网络"));
        assert h.status.contains("收齐") && !h.canResume && h.summary.contains("查不到");
        assert item(new JSONObject()).group==HistoryItem.ACTIVE;
        assert item(job("uploading",true).put("message","未找到本地原片")).group==HistoryItem.ATTENTION;
        for(String state:new String[]{"queued","publishing","checking"}) {
            h=item(job(state,false).put("message","电脑正在处理"));
            assert h.group==HistoryItem.ACTIVE && !h.canResume && h.percent==-1;
            assert h.summary.equals("电脑正在处理");
        }
        JSONArray rows=new JSONArray().put(row("B站","published").put("url","https://example.org/v?q=1"))
                .put(row("视频号","published")).put(row("抖音","failed").put("label","发布失败"));
        JSONObject partial=job("partial",true).put("results",rows);
        h=item(partial);
        assert h.group==HistoryItem.ATTENTION && h.summary.contains("抖音发布失败") && h.summary.contains("2/3");
        assert h.platforms.get(0).url.equals("https://example.org/v?q=1");
        assert h.platforms.get(1).url.isEmpty();
        assert h.platforms.get(2).label.equals("发布失败");
        assert !h.canResume && !h.canClean;
        assert !item(partial.put("state","done")).canClean; // inconsistent receipt
        rows.getJSONObject(2).put("state","published").remove("label");
        h=item(partial);
        assert h.group==HistoryItem.DONE && h.canClean && h.summary.contains("视频号");
        assert !h.summary.contains("https") && h.published==3;
        h=item(partial.put("paused",true));
        assert h.group==HistoryItem.ATTENTION && h.paused && !h.canResume && !h.canClean;
        assert !item(job("done",false)).canClean;
        assert item(job("error",true)).group==HistoryItem.ATTENTION;
        assert item(job("blocked",true)).group==HistoryItem.ATTENTION;
        assert item(job("checking",false).put("results",new JSONArray()
            .put(row("B站","awaiting_user")))).group==HistoryItem.ATTENTION;
        h=item(job("checking",false).put("results",new JSONArray().put(row("B站","pending"))));
        assert h.group==HistoryItem.ACTIVE && !h.canResume;
        h=item(ReceiptsTest.old());
        assert h.message.contains("尚未登记") && h.summary.contains("未登记");
        assert !item(job("done",true).put("results",new JSONArray().put(JSONObject.NULL))).canClean;
        for(String bad:new String[]{"","https://","https:///x","http://example.com","file:///sdcard/a",
                "https://name@example.com","javascript:alert(1)","https://example.org/\na","intent://host"}) {
            h=item(job("done",true).put("results",new JSONArray().put(row("平台","published").put("url",bad))));
            assert h.platforms.get(0).url.isEmpty():bad;
        }
        System.out.println("HistoryItem OK");
    }
}
