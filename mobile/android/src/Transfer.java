package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** A local outbox. Only an explicit Send creates a queue entry. */
public final class Transfer extends Service {
    static final String JOB = "job:";
    static final String CHANNEL = "delivery";
    private static final int LIVE = 11;
    private volatile Thread worker;
    private volatile long refresh;
    private volatile int latest;
    private NotificationManager manager;
    private SharedPreferences prefs;

    static List<String> jobs(Context c) {
        List<String> ids=new ArrayList<>();
        for(String key: Link.prefs(c).getAll().keySet()) if(key.startsWith(JOB)) ids.add(key.substring(JOB.length()));
        Collections.sort(ids);
        return ids;
    }
    static JSONObject read(Context c, String id) {
        try { return new JSONObject(Link.prefs(c).getString(JOB+id,"{}")); }
        catch(JSONException ex) { return new JSONObject(); }
    }
    static File file(Context c, String id) { return new File(c.getFilesDir(), id+".mp4"); }

    static void resume(Context c) {
        if (!Link.paired(c)) return;
        for (String id:jobs(c)) if (!read(c,id).optBoolean("finished")) {
            c.startForegroundService(new Intent(c,Transfer.class));
            return;
        }
    }
    static boolean submit(Context c, File draft) {
        String id = Long.toString(System.currentTimeMillis());
        File dest = file(c,id);
        if (dest.exists() || !draft.renameTo(dest)) return false;
        if (!Link.prefs(c).edit().putString(JOB+id,"{\"message\":\"等待传输\"}").commit()) {
            dest.renameTo(draft);
            return false;
        }
        resume(c);
        return true;
    }
    private Notification note(String text, boolean live) {
        PendingIntent p = PendingIntent.getActivity(this,0,new Intent(this,CameraActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("history",true),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("咬金拍").setContentText(text).setOnlyAlertOnce(true)
                .setContentIntent(p).setAutoCancel(!live).setOngoing(live).build();
    }
    private void save(String id,JSONObject job,String message,boolean done) throws JSONException {
        job.put("message",message).put("finished",done);
        prefs.edit().putString(JOB+id,job.toString()).putString("latest",message).apply();
        manager.notify(done?id.hashCode():LIVE,note(message,!done));
    }
    public IBinder onBind(Intent intent) {return null;}
    public void onCreate() {
        super.onCreate();
        prefs = Link.prefs(this);
        manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,"传输与发布",NotificationManager.IMPORTANCE_LOW));
    }
    public synchronized int onStartCommand(Intent intent,int flags,int id) {
        latest=id;
        refresh++;
        startForeground(LIVE,note("正在连接电脑",true));
        if(worker==null) {
            worker=new Thread(this::runQueue,"yaojin-transfer");
            worker.start();
        }
        return START_STICKY;
    }
    public void onTimeout(int id,int type) { stopSelf(); }
    public void onDestroy() {
        Thread w=worker;
        worker=null;
        if(w!=null) w.interrupt();
        super.onDestroy();
    }
    private void runQueue() {
        int delay=2;
        long stopAt = SystemClock.elapsedRealtime()+ 3*60*60*1000L;
        while(Thread.currentThread()==worker) {
            long round=refresh;
            int active=0;
            boolean offline=false;
            List<String> list=jobs(this);
            // Upload new recordings first. Poll previously delivered clips independently.
            list.sort(Comparator.comparing(id -> read(this,id).optBoolean("received")));
            for(String id:list) {
                if(Thread.currentThread()!=worker) return;
                JSONObject job=read(this,id);
                if(job.optBoolean("finished")) continue;
                active++;
                try {
                    deliver(id,job);
                } catch(InterruptedException e) { return; }
                catch(Exception ex) {
                    String message = job.optBoolean("received") ? "原片已送达，稍后查询发布结果" :
                            "等待连接，检查两端 Tailscale 和电脑接收端";
                    if(ex instanceof Link.Rejected || ex instanceof javax.net.ssl.SSLException)
                        message = ex instanceof Link.Rejected ? ex.getMessage() : "电脑身份校验失败，请重新配对";
                    try { save(id,job,message,false); } catch(JSONException ignored) {}
                    offline=true;
                    break;
                }
            }
            synchronized(this) {
                if(refresh!=round) continue;
                if(active==0 || SystemClock.elapsedRealtime()>=stopAt) {
                    worker=null;
                    stopSelfResult(latest);
                    return;
                }
            }
            int wait=offline?delay:12;
            delay=offline?Math.min(90,delay*2):2;
            try {
                for(int i=0;i<wait && round==refresh;i++) Thread.sleep(1000);
            } catch(InterruptedException e) {return;}
        }
    }
    private void deliver(String id,JSONObject job) throws Exception {
        File file=file(this,id);
        long length=file.length();
        if(length==0 || length>8L*1024*1024*1024) {
            save(id,job,length==0?"未找到本地原片":"文件超过 8 GB",true);
            return;
        }
        PowerManager.WakeLock lock=getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"yaojin:send");
        lock.acquire(30*60*1000L);
        try {
            Link link=Link.saved(this);
            String sha=job.optString("sha");
            if (sha.isEmpty()) {
                save(id,job,"正在核对原片",false);
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                try(InputStream in=new FileInputStream(file)) {
                    byte[] data=new byte[262144];
                    int n;
                    while((n=in.read(data))>0) digest.update(data,0,n);
                }
                sha=Link.hex(digest.digest());
                job.put("sha",sha);
            }
            String path="/jobs/"+sha;
            JSONObject response=link.call("GET",path,null,0,0,0);
            if (job.optBoolean("received") && response.getString("state").equals("new")) {
                save(id,job,"电脑没有找到原任务，请先核对发布记录",true);
                return;
            }
            if(response.getLong("offset")<length) {
                byte[] buf=new byte[2*1024*1024];
                try(RandomAccessFile in=new RandomAccessFile(file,"r")) {
                    while(response.getLong("offset")<length) {
                        if(Thread.currentThread()!=worker) throw new InterruptedException();
                        long offset=response.getLong("offset");
                        int n=(int)Math.min(length-offset,buf.length);
                        in.seek(offset);
                        in.readFully(buf,0,n);
                        save(id,job,"上传中  "+(offset*100/length)+"%",false);
                        response=link.call("PUT",path,buf,n,length,offset);
                        if(response.getLong("offset")<=offset) throw new IOException("重试");
                    }
                }
            }
            String state=response.getString("state");
            boolean done=Arrays.asList("done","blocked","error","partial").contains(state);
            job.put("received",true).put("state",state).put("results",response.optJSONArray("results"));
            save(id,job,response.optString("message","电脑已收齐"),done);
        } finally { if(lock.isHeld()) lock.release(); }
    }
}
