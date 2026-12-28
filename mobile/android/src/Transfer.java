package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.json.*;

/** Foreground delivery and the scheduler share the same durable outbox and writer. */
public final class Transfer extends Service {
    static final String JOB = "job:", CHANNEL = "delivery";
    static final ReentrantLock writer = new ReentrantLock(true);
    private static final int LIVE = 11;
    private static volatile boolean foreground;
    static boolean running() { return foreground; }
    private volatile Thread worker;
    private volatile long refresh;
    private int latest;
    private ConnectivityManager connectivity;
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) { wake(); }
    };

    static List<String> jobs(Context c) {
        List<String> ids=new ArrayList<>();
        for(String key:Link.prefs(c).getAll().keySet())
            if(key.startsWith(JOB) && key.substring(JOB.length()).matches("[0-9]{1,18}"))
                ids.add(key.substring(JOB.length()));
        Collections.sort(ids);
        return ids;
    }
    static JSONObject read(Context c, String id) {
        try { return new JSONObject(Link.prefs(c).getString(JOB+id,"{}")); }
        catch(JSONException ex) { return new JSONObject(); }
    }
    static String latestMessage(Context c) {
        String text=Link.prefs(c).getString("latest",null);
        if(text==null) return "电脑已配对  ·  点下方圆键录制";
        if(Receipts.legacy(text)) {
            List<String> ids=jobs(c);
            if(!ids.isEmpty()) text=Receipts.display(read(c,ids.get(ids.size()-1)),text);
        }
        return "最近发送  ·  "+text;
    }

    private static String checkedId;
    private static long nextReceiptCheck;
    // Reconcile the last unresolved receipt on return, including when the user never opens History.
    // Returning from the document picker should not repeatedly query the same offline PC.
    static synchronized void checkLatestReceipt(Context c) {
        if(!Link.paired(c)) return;
        List<String> ids=jobs(c);
        if(ids.isEmpty()) return;
        String id=ids.get(ids.size()-1);
        long now=SystemClock.elapsedRealtime();
        if(id.equals(checkedId) && now<nextReceiptCheck) return;
        if(!Receipts.eligible(read(c,id))) return;
        checkedId=id;
        nextReceiptCheck=now+60000;
        Context app=c.getApplicationContext();
        new Thread(()->{
            try { refreshReceipts(app,Collections.singletonList(id)); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
            catch(Exception ignored) {} // Offline: retain the old receipt. History can always retry.
        },"yaojin-latest-receipt").start();
    }
    // A PC may finish the same job after the phone has stopped polling. GET only.
    static void refreshReceipts(Context c) throws Exception {
        List<String> ids=jobs(c);
        Collections.reverse(ids);
        refreshReceipts(c,ids);
    }
    private static void refreshReceipts(Context c,List<String> ids) throws Exception {
        Link link=null;
        for(String id:ids) {
            Delivery.check();
            JSONObject job=read(c,id);
            if(!Receipts.eligible(job)) continue;
            if(link==null) link=Link.saved(c);
            if(!link.pin.equals(job.optString("sourcePin",link.pin))) continue;
            String before=job.toString();
            if(!Receipts.refresh(job,link)) continue;
            writer.lockInterruptibly();
            try {
                if(!link.token.equals(Link.prefs(c).getString("token",""))) return;
                if(before.equals(read(c,id).toString()))
                    save(c,id,job,job.getString("message"),true,false);
            } finally { writer.unlock(); }
        }
    }
    static File file(Context c, String id) { return new File(c.getFilesDir(), id+".mp4"); }
    static boolean pending(Context c) {
        if (!Link.paired(c)) return false;
        for(String id:jobs(c)) if(!read(c,id).optBoolean("finished")) return true;
        return false;
    }
    static void resume(Context c) {
        if (!pending(c)) return;
        RetryJob.schedule(c);
        try {
            c.startForegroundService(new Intent(c,Transfer.class));
        } catch (RuntimeException e) {
            Link.prefs(c).edit().putString("latest","后台受限，原片已保留，点这里继续传输").apply();
        }
    }
    static boolean submit(Context c, File draft, String sourceHash,JSONObject video) {
        JSONObject job=new JSONObject();
        try {
            job.put("message","等待传输").put("video",video)
                    .put("submittedAt",System.currentTimeMillis()).put("total",draft.length());
            if(!sourceHash.isEmpty())
                job.put("sourceSha",sourceHash).put("sourcePin",Link.prefs(c).getString("pin",""));
        } catch(JSONException e) {return false;}
        String id = Long.toString(System.currentTimeMillis());
        File dest = file(c,id);
        if (dest.exists() || Link.prefs(c).contains(JOB+id) || !draft.renameTo(dest)) return false;
        if (!Link.prefs(c).edit().putString(JOB+id,job.toString())
                .putString("latest","正在发送，点这里看进度").commit()) {
            Link.prefs(c).edit().remove(JOB+id).apply();
            dest.renameTo(draft);
            return false;
        }
        resume(c);
        return true;
    }
    private static Notification note(Context c,String text, boolean live) {
        PendingIntent p = PendingIntent.getActivity(c,0,new Intent(c,CameraActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("history",true),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(c.getApplicationInfo().loadLabel(c.getPackageManager()))
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true).setContentIntent(p).setAutoCancel(!live).setOngoing(live).build();
    }
    static void channel(Context c) {
        c.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"传输与发布",NotificationManager.IMPORTANCE_LOW));
    }
    private static void save(Context c,String id,JSONObject job,String message,boolean done,boolean live)
            throws JSONException {
        job.put("message",message).put("finished",done).put("updated",System.currentTimeMillis());
        SharedPreferences.Editor edit=Link.prefs(c).edit().putString(JOB+id,job.toString());
        List<String> ids=jobs(c);
        if(!ids.isEmpty() && id.equals(ids.get(ids.size()-1))) edit.putString("latest",message);
        edit.apply();
        if(done || live) {
            try { c.getSystemService(NotificationManager.class).notify(done?id.hashCode():LIVE,note(c,message,!done)); }
            catch(SecurityException ignored) {} // status remains visible in the app
        }
    }
    static final class Round {
        boolean more, failed;
    }
    // A single bad clip may not block later clips or hide a publication receipt.
    static Round pass(Context c, boolean live, long end) throws InterruptedException {
        Round round=new Round();
        writer.lockInterruptibly();
        try {
            List<String> ids=jobs(c);
            ids.sort(Comparator.comparing(id -> read(c,id).optBoolean("received")));
            for(String id:ids) {
                Delivery.check();
                if(SystemClock.elapsedRealtime()>=end) break;
                JSONObject job=read(c,id);
                if(job.optBoolean("finished")) continue;
                try {
                    Link link=Link.saved(c);
                    Delivery.advance(file(c,id),job,link,(message,done)->{
                        if("uploading".equals(job.optString("state"))) job.put("route",link.route());
                        save(c,id,job,message,done,live);
                    });
                    if(!job.optBoolean("finished") && !job.optBoolean("received")
                            && job.optLong("offset") < job.optLong("total")) round.more=true;
                } catch(InterruptedException e) { throw e; }
                catch(Exception ex) {
                    round.failed=true;
                    String why=Link.problem(c,ex);
                    String state=job.optBoolean("received") ? "电脑已收齐，暂时查不到结果" :
                            "已传 "+(job.optLong("offset")*100/Math.max(1,job.optLong("total")))+"%，原片已保留";
                    try {
                        job.remove("chunk");
                        save(c,id,job,state+"\n"+why,false,live);
                    } catch(JSONException ignored) {}
                }
            }
        } finally { writer.unlock(); }
        return round;
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onCreate() {
        super.onCreate();
        channel(this);
        connectivity=getSystemService(ConnectivityManager.class);
        try { connectivity.registerDefaultNetworkCallback(network); }
        catch(RuntimeException ignored) { connectivity=null; }
    }
    private synchronized void wake() { refresh++; notifyAll(); }
    @Override public synchronized int onStartCommand(Intent intent,int flags,int id) {
        latest=id;
        wake();
        startForeground(LIVE,note(this,"正在连接电脑",true));
        foreground=true;
        if(worker==null) {
            worker=new Thread(this::runQueue,"yaojin-transfer");
            worker.start();
        }
        return START_NOT_STICKY;
    }
    @Override public void onTimeout(int id,int type) { stopSelf(); }
    @Override public synchronized void onDestroy() {
        foreground=false;
        if(connectivity!=null) connectivity.unregisterNetworkCallback(network);
        if(worker!=null) worker.interrupt();
        worker=null;
        super.onDestroy();
    }
    private void runQueue() {
        int delay=2;
        long stopAt=SystemClock.elapsedRealtime()+3*60*60*1000L;
        long offlineSince=0;
        try {
            while(Thread.currentThread()==worker) {
                long round=refresh;
                PowerManager.WakeLock lock=getSystemService(PowerManager.class)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"yaojin:send");
                lock.acquire(15*60*1000L);
                Round result;
                try { result=pass(this,true,stopAt); }
                finally { if(lock.isHeld()) lock.release(); }
                synchronized(this) {
                    if(refresh!=round) { delay=2; offlineSince=0; continue; }
                    long now=SystemClock.elapsedRealtime();
                    if(!result.failed || result.more) offlineSince=0;
                    else if(offlineSince==0) offlineSince=now;
                    boolean pending=pending(this);
                    if(!pending || now>=stopAt || (offlineSince>0 && now-offlineSince>180000)) {
                        if(!pending) RetryJob.cancel(this);
                        worker=null;
                        stopSelfResult(latest);
                        return;
                    }
                    if(result.more) continue;
                    wait((result.failed?delay:15)*1000L);
                    delay=result.failed?Math.min(60,delay*2):2;
                }
            }
        } catch(InterruptedException ignored) {}
    }
}
