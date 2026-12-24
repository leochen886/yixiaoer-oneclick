package cn.yaojin.camera;

import org.json.*;

public final class ReceiptsTest {
    static final String LEGACY="未全部发布，请查看麦田";
    static final String SHA="abcde123abcde123abcde123abcde123abcde123abcde123abcde123abcde123";
    static JSONArray rows(String first,String second) throws Exception {
        return new JSONArray()
            .put(new JSONObject().put("platform","douyin").put("state",first))
            .put(new JSONObject().put("platform","channels").put("state",second));
    }
    static JSONObject old() throws Exception {
        return new JSONObject().put("sha",SHA).put("received",true).put("finished",true)
            .put("state","partial").put("total",123).put("offset",123)
            .put("message",LEGACY).put("results",rows("new","new"));
    }
    static Delivery.Remote pc(JSONObject response) {
        return (method,path,body,size,total,offset)->{
            assert method.equals("GET") && path.equals("/jobs/"+SHA);
            assert body==null && size==0 && total==0 && offset==0;
            return response;
        };
    }
    public static void main(String[] args) throws Exception {
        JSONObject job=old();
        String explanation=Receipts.display(job,LEGACY);
        assert explanation.contains("未登记") && !explanation.contains("查看麦田");
        assert !explanation.contains("余额");
        String reason="电脑已收片，麦田尚未登记。DeepSeek 余额不足，无需重传";
        assert Receipts.display(job,reason).equals(reason);
        assert Receipts.display(old().put("results",rows("published","new")),LEGACY).equals(LEGACY);
        assert Receipts.display(old().put("results",new JSONArray()),LEGACY).equals(LEGACY);

        JSONObject ok=new JSONObject().put("state","done").put("message","全部已发布")
            .put("offset",123).put("results",rows("published","published"));
        JSONObject changedTargets=new JSONObject(ok.toString());
        changedTargets.getJSONArray("results").getJSONObject(0).put("platform","xhs");
        JSONObject duplicateTarget=new JSONObject(ok.toString());
        duplicateTarget.getJSONArray("results").getJSONObject(0).put("platform","channels");
        for(JSONObject reply:new JSONObject[]{new JSONObject().put("state","new").put("offset",0),
                new JSONObject().put("state","uploading").put("offset",1),
                changedTargets, duplicateTarget,
                new JSONObject(ok.toString()).put("offset",99),
                new JSONObject(ok.toString()).put("results",rows("published","new")),
                new JSONObject(ok.toString()).put("results",new JSONArray()),
                new JSONObject(ok.toString()).put("results",new JSONArray().put(ok.getJSONArray("results").get(0)))}) {
            String before=job.toString();
            assert !Receipts.refresh(job,pc(reply));
            assert job.toString().equals(before);
        }
        assert Receipts.refresh(job,pc(ok));
        assert job.getString("state").equals("done") && job.getBoolean("finished");
        assert job.getString("message").equals("全部已发布");
        assert job.getJSONArray("results").getJSONObject(1).getString("state").equals("published");
        Delivery.Remote never=(method,path,body,size,total,offset)->{throw new AssertionError();};
        assert !Receipts.refresh(job,never);
        assert !Receipts.refresh(old().put("paused",true),never);
        assert !Receipts.refresh(old().put("received",false),never);
        assert !Receipts.refresh(old().put("finished",false),never);
        assert !Receipts.refresh(old().put("sha","bad"),never);
        assert !Receipts.refresh(old().put("offset",12),never);
        assert !Receipts.refresh(old().put("results",new JSONArray()),never);
        assert Receipts.refresh(old().put("state","blocked"),pc(ok));
        System.out.println("Receipts OK");
    }
}
