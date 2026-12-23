package cn.yaojin.camera;

import android.content.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

final class Link implements Delivery.Remote {
    static final String TAILSCALE="com.tailscale.ipn";
    private static final ScheduledExecutorService timers=Executors.newSingleThreadScheduledExecutor();

    static String problem(Context c, Exception error) {
        if(error instanceof Rejected) return error.getMessage();
        if(error instanceof SSLHandshakeException || error instanceof SSLPeerUnverifiedException)
            return "电脑身份校验失败，请核对电脑后重新扫码";
        try {
            android.net.ConnectivityManager cm=c.getSystemService(android.net.ConnectivityManager.class);
            android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(cm.getActiveNetwork());
            if(caps==null) return "手机没有网络，请打开流量或 Wi-Fi";
            if(!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))
                return "未检测到 VPN，请打开 Tailscale 并连接";
        } catch(RuntimeException ignored) {}
        if(error instanceof SocketTimeoutException) return "连接超时，请检查两端 Tailscale 和电脑接收端";
        return "连不上电脑，请检查两端 Tailscale 和电脑接收端";
    }
    static final class Rejected extends IOException {
        final int code;
        Rejected(int code, String text) { super(text); this.code = code; }
    }
    final String host, pin, token;
    final SSLSocketFactory factory;
    private Lan direct;
    String route() { return direct==null?"Tailscale":"同网直传"; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("camera", Context.MODE_PRIVATE); }
    static boolean paired(Context c) { return prefs(c).contains("token"); }
    static Link saved(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        Link link=new Link(p.getString("host",""), p.getString("pin",""), p.getString("token",""));
        link.direct=Lan.find(c);
        return link;
    }
    static String check(Context c) throws Exception {
        Link link=saved(c);
        link.call("GET","/ping",null,0,0,0);
        return "电脑在线  ·  "+link.route();
    }
    static void pair(Context c, String code) throws Exception {
        String[] v = code.split("\\|", -1);
        if (v.length != 4 || !v[0].equals("YJ1") || !v[3].matches("[A-Za-z0-9_-]{32}"))
            throw new IOException("请扫电脑接收端上的配对码");
        Link candidate = new Link(v[1], v[2], v[3]);
        String token = candidate.call("POST", "/pair", null, 0, 0, 0).getString("token");
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new IOException("配对未成功");
        if (!prefs(c).edit().remove("wifi").putString("host", v[1]).putString("pin", v[2]).putString("token",token).commit())
            throw new IOException("无法保存配对，检查手机存储空间");
    }
    static String hex(byte[] data) {
        StringBuilder out = new StringBuilder();
        for (byte b : data) out.append(Integer.toHexString(256 + (b & 255)).substring(1));
        return out.toString();
    }
    Link(String host, String pin, String token) throws Exception {
        if (!host.matches("100\\.[0-9]{2,3}\\.[0-9]{1,3}\\.[0-9]{1,3}") ||
            !pin.matches("[0-9a-f]{64}")) throw new IOException("电脑配对信息无效");
        String[] ip = host.split("\\.");
        for (int i=1; i<4; i++) {
            int n = Integer.parseInt(ip[i]);
            if (n > 255 || (i == 1 && (n < 64 || n > 127)) || !Integer.toString(n).equals(ip[i]))
                throw new IOException("请输入有效的 Tailscale 地址");
        }
        this.host = host;
        this.pin = pin;
        this.token = token;
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException();
            }
            public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try {
                    if (chain == null || chain.length != 1) throw new CertificateException();
                    chain[0].checkValidity();
                    if (!pin.equals(hex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))))
                        throw new CertificateException("电脑身份不符");
                } catch (GeneralSecurityException e) { throw new CertificateException(e); }
            }
        }}, null);
        factory = ctx.getSocketFactory();
    }
    public JSONObject call(String method, String path, byte[] body, int size, long total, long offset) throws Exception {
        if(direct!=null) {
            try { return request(method,path,body,size,total,offset); }
            catch(Rejected rejected) { throw rejected; }
            catch(IOException | JSONException e) {
                direct=null;
                // A lost PUT response is ambiguous. Query the original receiver before continuing.
                if("PUT".equals(method)) return request("GET",path,null,0,0,0);
            }
        }
        return request(method,path,body,size,total,offset);
    }
    private JSONObject request(String method,String path,byte[] body,int size,long total,long offset) throws Exception {
        HttpsURLConnection conn=direct!=null?direct.connect(path):
            (HttpsURLConnection)new URL("https://"+host+":47621/v1"+path).openConnection(Proxy.NO_PROXY);
        String destination=direct!=null?direct.address:host;
        // A read timeout alone does not bound a blocked request-body write.
        ScheduledFuture<?> timeout=timers.schedule(conn::disconnect,60,TimeUnit.SECONDS);
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setSSLSocketFactory(factory);
            conn.setHostnameVerifier((h,s) -> h.equals(destination));
            conn.setConnectTimeout(direct==null?9000:1800);
            conn.setReadTimeout(direct==null?45000:8000);
            conn.setRequestMethod(method);
            conn.setRequestProperty("Authorization", "Bearer "+token);
            if (!method.equals("GET")) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(size);
                conn.setRequestProperty("X-Offset", Long.toString(offset));
                conn.setRequestProperty("X-Total", Long.toString(total));
                conn.setRequestProperty("Content-Type","application/octet-stream");
                try (OutputStream out=conn.getOutputStream()) { if (size>0) out.write(body,0,size); }
            }
            int status = conn.getResponseCode();
            InputStream stream = status == 200 ? conn.getInputStream() : conn.getErrorStream();
            if (stream==null) throw new Rejected(status, "连接电脑失败");
            StringBuilder text = new StringBuilder();
            try (BufferedReader in=new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line=in.readLine())!=null) {
                    if(text.length()+line.length()>131072) throw new IOException("回执过长");
                    text.append(line);
                }
            }
            JSONObject answer = new JSONObject(text.toString());
            if(status!=200) throw new Rejected(status, answer.optString("error","请求失败"));
            return answer;
        } finally { timeout.cancel(false); conn.disconnect(); }
    }
}
