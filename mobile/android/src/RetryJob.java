package cn.yaojin.camera;

import android.app.job.*;
import android.content.*;
import android.os.SystemClock;

/** Persist a network-constrained fallback before starting foreground work, including across reboot. */
public final class RetryJob extends JobService {
    private static final int ID=47621;
    private volatile Thread worker;
    static void schedule(Context c) {
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        try {
            if(scheduler.getPendingJob(ID)==null) {
                JobInfo job=new JobInfo.Builder(ID,new ComponentName(c,RetryJob.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true).setMinimumLatency(90000)
                        .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_LINEAR).build();
                scheduler.schedule(job);
            }
        } catch(RuntimeException ignored) {} // the foreground sender can still run
    }
    static void cancel(Context c) { c.getSystemService(JobScheduler.class).cancel(ID); }
    @Override public boolean onStartJob(JobParameters params) {
        if(!Transfer.pending(this)) return false;
        Transfer.channel(this);
        worker=new Thread(()->{
            long end=SystemClock.elapsedRealtime()+4*60*1000L;
            try {
                while(SystemClock.elapsedRealtime()<end && !Transfer.running()
                        && Transfer.pass(this,false,end).more) Delivery.check();
            } catch(InterruptedException ignored) { return; }
            if(Thread.currentThread()==worker) jobFinished(params,Transfer.pending(this));
        },"yaojin-retry");
        worker.start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) {
        Thread old=worker;
        worker=null;
        if(old!=null) old.interrupt();
        return Transfer.pending(this);
    }
}
