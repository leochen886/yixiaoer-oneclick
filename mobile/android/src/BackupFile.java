package cn.yaojin.camera;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

/**
 * YJB1. Encrypted inventory followed by the listed media in order.
 * Bound memory even on multi-GB videos. Each record is authenticated before use.
 */
final class BackupFile {
    private static final int MAGIC=0x594a4231, BLOCK=512*1024, MAX_INDEX=16*1024*1024, TAG=16;
    private final SecretKey key;
    private long sequence;

    private BackupFile(char[] password,byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec=new PBEKeySpec(password,salt,600000,256);
        try {
            SecretKeyFactory factory=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            key=new SecretKeySpec(factory.generateSecret(spec).getEncoded(),"AES");
        } finally { spec.clearPassword(); }
    }
    private byte[] record(int mode,byte[] data,int length) throws GeneralSecurityException {
        // A fresh random 128-bit salt gives every archive a separate key.
        byte[] iv=ByteBuffer.allocate(12).putInt(MAGIC).putLong(sequence++).array();
        Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(mode,key,new GCMParameterSpec(128,iv));
        return aes.doFinal(data,0,length);
    }
    static boolean id(String name) { return name.matches("[0-9]{1,18}"); }
    static List<String> ids(JSONObject jobs) throws IOException {
        List<String> list=new ArrayList<>();
        for(Iterator<String> it=jobs.keys();it.hasNext();) {
            String name=it.next();
            if(!id(name) || jobs.optJSONObject(name)==null) throw new IOException("发送记录格式错误");
            list.add(name);
        }
        Collections.sort(list);
        return list;
    }
    static void write(OutputStream stream, char[] password, JSONObject data, File dir) throws Exception {
        JSONObject jobs=data.getJSONObject("jobs");
        List<String> names=ids(jobs);
        names.add(0,"draft");
        names.add(0,VideoImport.PICKED);
        JSONArray media=new JSONArray();
        for(String name:names) {
            File f=new File(dir,name+".mp4");
            if(f.isFile() && f.length()>0) {
                if(f.length()>Delivery.LIMIT) throw new IOException("文件太大");
                media.put(new JSONObject().put("id",name).put("size",f.length()));
            }
        }
        data.put("media",media);
        byte[] index=data.toString().getBytes(StandardCharsets.UTF_8);
        if(index.length>MAX_INDEX) throw new IOException("记录太多");
        DataOutputStream out=new DataOutputStream(stream);
        byte[] salt=new byte[16];
        new SecureRandom().nextBytes(salt);
        BackupFile file=new BackupFile(password,salt);
        out.writeInt(MAGIC);
        out.write(salt);
        out.writeInt(index.length);
        out.write(file.record(Cipher.ENCRYPT_MODE,index,index.length));
        byte[] buf=new byte[BLOCK];
        for(int i=0;i<media.length();i++) {
            JSONObject item=media.getJSONObject(i);
            File source=new File(dir,item.getString("id")+".mp4");
            try(DataInputStream video=new DataInputStream(new FileInputStream(source))) {
                for(long left=item.getLong("size");left>0;left-=BLOCK) {
                    int n=(int)Math.min(left,BLOCK);
                    video.readFully(buf,0,n);
                    out.write(file.record(Cipher.ENCRYPT_MODE,buf,n));
                }
                if(video.read()!=-1) throw new IOException("原片发生变化");
            }
        }
        out.flush();
    }
    /** Always extract into a new private staging directory. Never trust file paths from a backup. */
    static JSONObject read(InputStream stream,char[] password,File stage) throws Exception {
        DataInputStream in=new DataInputStream(stream);
        if(in.readInt()!=MAGIC) throw new IOException("备份格式错误");
        byte[] salt=new byte[16];
        in.readFully(salt);
        int length=in.readInt();
        if(length<=0 || length>MAX_INDEX) throw new IOException("记录长度错误");
        BackupFile file=new BackupFile(password,salt);
        byte[] index=new byte[length+TAG];
        in.readFully(index);
        JSONObject data=new JSONObject(new String(file.record(Cipher.DECRYPT_MODE,index,index.length),
                StandardCharsets.UTF_8));
        JSONObject jobs=data.getJSONObject("jobs");
        Set<String> allowed=new HashSet<>(ids(jobs));
        allowed.add("draft");
        allowed.add(VideoImport.PICKED);
        JSONArray media=data.getJSONArray("media");
        byte[] buf=new byte[BLOCK+TAG];
        for(int i=0;i<media.length();i++) {
            JSONObject item=media.getJSONObject(i);
            String name=item.getString("id");
            long size=item.getLong("size");
            if(!allowed.remove(name) || size<=0 || size>Delivery.LIMIT) throw new IOException("原片信息错误");
            if(size+16*1024*1024>stage.getUsableSpace()) throw new IOException("手机存储空间不足");
            File target=new File(stage,name+".mp4");
            if(!target.createNewFile()) throw new IOException("重复文件");
            try(FileOutputStream out=new FileOutputStream(target)) {
                for(long left=size;left>0;left-=BLOCK) {
                    int n=(int)Math.min(left,BLOCK)+TAG;
                    in.readFully(buf,0,n);
                    out.write(file.record(Cipher.DECRYPT_MODE,buf,n));
                }
                out.getFD().sync();
            }
            JSONObject job=jobs.optJSONObject(name);
            if(job!=null && job.has("sha") && !Delivery.digest(target).equals(job.getString("sha")))
                throw new IOException("原片与记录不符");
        }
        if(in.read()!=-1) throw new IOException("备份内容异常");
        return data;
    }
}
