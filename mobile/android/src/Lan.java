package cn.yaojin.camera;

import android.content.*;
import android.net.*;
import java.net.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;

/** Only a Wi-Fi neighbor can be a candidate. The existing TLS pin still authenticates it. */
final class Lan {
    static final int PORT=47623;
    final Network wifi;
    final String address;

    private Lan(Network wifi,String address) {
        this.wifi=wifi;
        this.address=address;
    }
    static boolean valid(String host) {
        if(!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] parts=host.split("\\.");
        for(String p:parts) if(Integer.parseInt(p)>255 || (p.startsWith("0") && p.length()>1)) return false;
        int a=Integer.parseInt(parts[0]), b=Integer.parseInt(parts[1]);
        return a==10 || (a==192 && b==168) || (a==172 && b>=16 && b<=31);
    }
    static boolean nearby(byte[] ip,byte[] peer,int bits) {
        if(ip.length!=4 || peer.length!=4 || bits<8 || bits>30) return false;
        int one=ByteBuffer.wrap(ip).getInt(), two=ByteBuffer.wrap(peer).getInt();
        int mask=-1<<(32-bits);
        return (one&mask)==(two&mask) && one!=two && (two&~mask)!=0 && (two&~mask)!=~mask;
    }
    static Lan find(Context c) {
        String manual=Link.prefs(c).getString("wifi","");
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        try {
            for(Network network:cm.getAllNetworks()) {
                NetworkCapabilities caps=cm.getNetworkCapabilities(network);
                if(caps==null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties props=cm.getLinkProperties(network);
                if(props==null) continue;
                for(LinkAddress addr:props.getLinkAddresses()) {
                    InetAddress base=addr.getAddress();
                    int bits=addr.getPrefixLength();
                    if(!(base instanceof Inet4Address) || !valid(base.getHostAddress()) || bits<8 || bits>30)
                        continue;
                    byte[] local=base.getAddress();
                    if(valid(manual) && nearby(local,InetAddress.getByName(manual).getAddress(),bits))
                        return new Lan(network,manual);
                    String found=discover(network,local,bits);
                    if(found!=null) return new Lan(network,found);
                }
            }
        } catch(IOException | RuntimeException ignored) {}
        return null;
    }
    private static String discover(Network network,byte[] local,int bits) throws IOException {
        // Discovery contains no credentials, fingerprints or video metadata.
        byte[] nonce=new byte[16];
        new SecureRandom().nextBytes(nonce);
        byte[] query=("YJQ1 "+Link.hex(nonce)).getBytes(StandardCharsets.US_ASCII);
        int ipv4=ByteBuffer.wrap(local).getInt();
        int broadcast=ipv4 | (-1>>>bits);
        InetAddress target=InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(broadcast).array());
        try(DatagramSocket socket=new DatagramSocket()) {
            network.bindSocket(socket);
            socket.setBroadcast(true);
            socket.setSoTimeout(400);
            socket.send(new DatagramPacket(query,query.length,target,PORT));
            query[2]='A';
            byte[] reply=new byte[query.length+1];
            DatagramPacket incoming=new DatagramPacket(reply,reply.length);
            socket.receive(incoming);
            InetAddress peer=incoming.getAddress();
            if(incoming.getPort()==PORT && incoming.getLength()==query.length &&
                    Arrays.equals(query,Arrays.copyOf(reply,query.length)) && valid(peer.getHostAddress())
                    && nearby(local,peer.getAddress(),bits)) return peer.getHostAddress();
        }
        return null;
    }
    HttpsURLConnection connect(String path) throws IOException {
        return (HttpsURLConnection)wifi.openConnection(new URL("https://"+address+":"+PORT+"/v1"+path),
                                                      java.net.Proxy.NO_PROXY);
    }
}
