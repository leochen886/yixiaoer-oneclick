package cn.yaojin.camera;

import java.net.InetAddress;

public class LanTest {
    public static void main(String[] args) throws Exception {
        for(String bad:new String[]{"example.com","127.0.0.1","0.0.0.0","100.66.1.2","8.8.8.8",
                "172.32.1.9","192.168.500.9","10.0.01.2","192.168.1.1/path","10.0.1.1:443"})
            assert !Lan.valid(bad);
        for(String ip:new String[]{"172.31.10.1","192.168.4.6","10.0.2.2"}) assert Lan.valid(ip);
        byte[] local=InetAddress.getByName("192.168.9.12").getAddress();
        assert Lan.nearby(local,InetAddress.getByName("192.168.9.101").getAddress(),24);
        assert !Lan.nearby(local,local,24);
        assert !Lan.nearby(local,InetAddress.getByName("192.168.10.101").getAddress(),24);
        assert !Lan.nearby(local,InetAddress.getByName("192.168.9.255").getAddress(),24);
        assert !Lan.nearby(local,InetAddress.getByName("192.168.9.0").getAddress(),24);
        System.out.println("LAN scope OK");
    }
}
