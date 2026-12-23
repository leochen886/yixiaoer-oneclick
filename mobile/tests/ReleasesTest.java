package cn.yaojin.camera;

import org.json.*;

public class ReleasesTest {
    static JSONObject entry(String tag,String file) throws Exception {
        JSONObject a=new JSONObject().put("name",file).put("state","uploaded").put("size",555000)
            .put("browser_download_url","https://example.invalid/other.apk");
        return new JSONObject().put("draft",false).put("prerelease",false).put("tag_name",tag)
            .put("body","hello").put("assets",new JSONArray().put(a));
    }
    static JSONObject item(int code) throws Exception {
        return entry("camera-v0.2.0+"+code,"YaojinCamera-0.2.0.apk");
    }
    public static void main(String[] args) throws Exception {
        assert Releases.FEED.equals("https://api.github.com/repos/leochen886/yixiaoer-oneclick/releases?per_page=100");
        // The 0.2.1 app needs the original asset name to discover the renamed app.
        JSONArray localName=new JSONArray().put(entry("camera-v0.2.2+4","来哥自媒体.apk"));
        assert Releases.latest(localName.toString(),3)==null;
        JSONArray branded=new JSONArray().put(entry("camera-v0.2.2+4","YaojinCamera-0.2.2.apk"))
            .put(entry("camera-v0.2.1+3","YaojinCamera-0.2.1.apk"));
        Releases upgrade=Releases.latest(branded.toString(),3);
        assert upgrade!=null && upgrade.code==4 && upgrade.name.equals("0.2.2");
        assert upgrade.download.equals("https://github.com/leochen886/yixiaoer-oneclick/releases/download/camera-v0.2.2%2B4/YaojinCamera-0.2.2.apk");
        assert Releases.latest(branded.toString(),4)==null;
        JSONArray feed=new JSONArray().put(item(2)).put(item(9)).put(item(4)).put(item(18).put("draft",true))
            .put(item(20).put("prerelease",true)).put(item(21).put("draft",JSONObject.NULL))
            .put(entry("camera-v0.2.0+26","Other.apk")).put(item(28).put("assets",new JSONArray()));
        for(String bad:new String[]{"v0.2.0+35","camera-v0.2.0+52/evil","camera-v0.2.0+54?url=test",
                "camera-v0.2.0+077","camera-v0.2.0+2100000001","camera-v0.2.0+34#test","camera-v0.2.0-test+22"})
            feed.put(entry(bad,"YaojinCamera-0.2.0.apk"));
        JSONObject empty=item(99), incomplete=item(33);
        empty.getJSONArray("assets").getJSONObject(0).put("size",0);
        incomplete.getJSONArray("assets").getJSONObject(0).put("state","open");
        feed.put(empty).put(incomplete);
        Releases release=Releases.latest(feed.toString(),1);
        assert release.code==9 && release.name.equals("0.2.0") && release.notes.equals("hello");
        assert release.download.equals("https://github.com/leochen886/yixiaoer-oneclick/releases/download/camera-v0.2.0%2B9/YaojinCamera-0.2.0.apk");
        assert Releases.latest(feed.toString(),9)==null && Releases.latest("[]",1)==null;
        try { Releases.latest("{}",1); throw new AssertionError(); } catch(JSONException expected) {}
        System.out.println("Releases OK");
    }
}
