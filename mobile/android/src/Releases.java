package cn.yaojin.camera;

import java.io.*;
import java.net.URL;
import java.util.regex.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** Public metadata only. Neither links nor APK names from untrusted fields are opened. */
final class Releases {
    static final String REPO="leochen886/yixiaoer-oneclick";
    static final String FEED="https://api.github.com/repos/"+REPO+"/releases?per_page=100";
    static final String PAGE="https://github.com/"+REPO+"/releases";
    private static final Pattern TAG=Pattern.compile("camera-v([0-9]+\\.[0-9]+\\.[0-9]+)\\+([1-9][0-9]{0,9})");
    final String name, notes, download;
    final int code;
    final long bytes;
    private Releases(String tag,String version,int code,long size,String notes) {
        this.code=code;
        name=version;
        bytes=size;
        this.notes=notes.length()>400?notes.substring(0,400)+"…":notes;
        download=PAGE+"/download/"+tag.replace("+","%2B")+"/"+asset(version);
    }
    static String asset(String version) { return "YaojinCamera-"+version+".apk"; }

    static Releases latest(String data,int installed) throws JSONException {
        JSONArray releases=new JSONArray(data);
        Releases best=null;
        for(int i=0;i<releases.length();i++) {
            JSONObject row=releases.optJSONObject(i);
            if(row==null || !Boolean.FALSE.equals(row.opt("draft")) ||
                    !Boolean.FALSE.equals(row.opt("prerelease"))) continue;
            String tag=row.optString("tag_name");
            if(tag.length()>64) continue;
            Matcher match=TAG.matcher(tag);
            if(!match.matches()) continue;
            long code=Long.parseLong(match.group(2));
            if(code>2100000000L || code<=(best==null?installed:best.code)) continue;
            String version=match.group(1);
            JSONArray assets=row.optJSONArray("assets");
            if(assets==null) continue;
            for(int n=0;n<assets.length();n++) {
                JSONObject a=assets.optJSONObject(n);
                if(a==null || !"uploaded".equals(a.optString("state"))
                        || !asset(version).equals(a.optString("name"))) continue;
                Object raw=a.opt("size");
                if(!(raw instanceof Integer || raw instanceof Long)) continue;
                long size=((Number)raw).longValue();
                if(size<=0 || size>256L*1024*1024) continue;
                String notes=row.opt("body") instanceof String?row.optString("body").trim():"";
                best=new Releases(tag,version,(int)code,size,notes);
                break;
            }
        }
        return best;
    }
    static String request() throws IOException {
        HttpsURLConnection conn=(HttpsURLConnection)new URL(FEED).openConnection();
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent","YaojinCamera-Android");
            conn.setRequestProperty("Accept","application/vnd.github+json");
            if(conn.getResponseCode()!=200) throw new IOException("GitHub unavailable");
            try(InputStream in=conn.getInputStream()) {
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];
                int len;
                while((len=in.read(buf))!=-1) {
                    if(out.size()+len>4*1024*1024) throw new IOException("Release list too large");
                    out.write(buf,0,len);
                }
                return out.toString("UTF-8");
            }
        } finally { conn.disconnect(); }
    }
}
