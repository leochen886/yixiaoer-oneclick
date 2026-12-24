package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.text.format.DateFormat;
import android.text.util.Linkify;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** Live, scrollable receipts. A connection check never sends a video. */
final class History {
    private final CameraActivity a;
    private final TextView body;
    private final AlertDialog dialog;
    private final Button retry, vpn, restored;
    private boolean checking;

    History(CameraActivity a,Runnable returnToRecording) {
        this.a=a;
        LinearLayout panel=new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(a.dp(20),a.dp(12),a.dp(20),0);
        LinearLayout buttons=new LinearLayout(a);
        panel.addView(buttons);
        retry=button(buttons,"继续传输",()->{
            Transfer.resume(a);
            a.toast("正在连接电脑，将从上次进度继续");
        });
        button(buttons,"检查连接",this::check);
        vpn=button(panel,"打开 Tailscale",this::tailscale);
        restored=button(panel,"查看已暂停的备份",this::paused);
        ScrollView scroll=new ScrollView(a);
        panel.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        body=new TextView(a);
        body.setTextSize(15);
        body.setPadding(0,a.dp(14),0,a.dp(12));
        body.setLineSpacing(a.dp(3),1);
        body.setTextIsSelectable(true);
        body.setAutoLinkMask(Linkify.WEB_URLS);
        scroll.addView(body);
        dialog=new AlertDialog.Builder(a).setTitle("发送记录").setView(panel)
            .setNegativeButton(returnToRecording!=null?"返回录制草稿":"返回",null)
            .setNeutralButton("清理已发布原片",(v,i)->clean()).create();
        if(returnToRecording!=null) dialog.setCanceledOnTouchOutside(false);
        Thread receipts=new Thread(()->{
            try { Transfer.refreshReceipts(a.getApplicationContext()); }
            catch(InterruptedException ignored) { Thread.currentThread().interrupt(); }
            catch(Exception e) {
                a.main.post(()->{ if(dialog.isShowing()) a.toast("暂时无法核对发布结果，已保留上次记录"); });
            }
        },"yaojin-receipts");
        dialog.setOnDismissListener(d->{
            a.main.removeCallbacks(tick);
            receipts.interrupt();
            if(returnToRecording!=null && !a.isDestroyed() && !a.isFinishing()) returnToRecording.run();
        });
        dialog.show();
        tick.run();
        if(Link.paired(a)) receipts.start();
    }
    private Button button(LinearLayout row,String label,Runnable action) {
        Button b=new Button(a);
        b.setAllCaps(false); b.setText(label); b.setTextSize(14); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setOnClickListener(v->action.run());
        row.addView(b,new LinearLayout.LayoutParams(row.getOrientation()==LinearLayout.VERTICAL?-1:0,-2,1));
        return b;
    }
    void check() {
        if(!Link.paired(a)) { a.toast("请先连接电脑"); return; }
        if(checking) return;
        checking=true;
        a.toast("正在检查电脑连接…");
        new Thread(()->{
            String text;
            try {
                text=Link.check(a);
            } catch(Exception e) { text=Link.problem(a,e); }
            String result=text;
            a.main.post(()->{checking=false; if(dialog.isShowing()) a.toast(result);});
        },"yaojin-ping").start();
    }
    private void tailscale() {
        Intent intent=a.getPackageManager().getLaunchIntentForPackage(Link.TAILSCALE);
        try {
            if(intent!=null) { a.startActivity(intent); return; }
        } catch(ActivityNotFoundException ignored) {}
        a.toast("请在手机上安装并打开 Tailscale");
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(!dialog.isShowing() || a.isDestroyed()) return;
            List<String> ids=Transfer.jobs(a);
            Collections.reverse(ids);
            boolean pending=false, complete=false, paused=false;
            StringBuilder rows=new StringBuilder();
            for(String id:ids) {
                JSONObject job=Transfer.read(a,id);
                boolean finished=job.optBoolean("finished");
                pending|=!finished;
                paused|=job.optBoolean("paused");
                complete|="done".equals(job.optString("state")) && Transfer.file(a,id).exists();
                rows.append(DateFormat.format("MM/dd HH:mm",Long.parseLong(id)))
                    .append("  ·  ").append(Receipts.display(job,job.optString("message","等待传输"))).append('\n');
                long total=job.optLong("total");
                if(!finished && !job.optBoolean("received") && total>0)
                    rows.append(String.format(Locale.ROOT,"电脑已收 %.2f / %.2f MB  %s\n",
                                job.optLong("offset")/1e6,total/1e6,job.optString("route")));
                if(!finished && job.has("updated"))
                    rows.append("上次更新 ").append(DateFormat.format("HH:mm:ss",job.optLong("updated"))).append('\n');
                JSONArray platforms=job.optJSONArray("results");
                if(platforms!=null) for(int i=0;i<platforms.length();i++) {
                    JSONObject p=platforms.optJSONObject(i);
                    if(p==null) continue;
                    String label=p.optString("label");
                    if(label.isEmpty()) label="published".equals(p.optString("state"))?"已发布":"待核对";
                    rows.append(p.optString("name")).append(" · ").append(label).append('\n');
                    String url=p.optString("url");
                    if(url.startsWith("https://")) rows.append(url).append('\n');
                }
                rows.append('\n');
            }
            if(ids.isEmpty()) rows.append("还没有发送过视频。录制或选择本地视频后，在预览页点「发送」。");
            if(pending) rows.append("断线后会自动重试。保持电脑接收端开启，在家可开同网直传，出门请连接 Tailscale。");
            if(!rows.toString().contentEquals(body.getText())) body.setText(rows.toString());
            retry.setEnabled(pending && Link.paired(a));
            a.visible(vpn,Link.paired(a));
            a.visible(restored,paused);
            a.visible(dialog.getButton(AlertDialog.BUTTON_NEUTRAL),complete);
            a.main.postDelayed(this,1000);
        }
    };
    private void paused() {
        List<String> ids=new ArrayList<>(), text=new ArrayList<>();
        for(String id:Transfer.jobs(a)) if(Transfer.read(a,id).optBoolean("paused")) {
            ids.add(id);
            text.add(DateFormat.format("yyyy/MM/dd HH:mm:ss",Long.parseLong(id)).toString());
        }
        if(!Link.paired(a)) { a.toast("请先在设置里连接电脑"); return; }
        new AlertDialog.Builder(a).setTitle("选择一条恢复的记录")
            .setItems(text.toArray(new String[0]),(d,i)->{
                String id=ids.get(i);
                JSONObject job=Transfer.read(a,id);
                new AlertDialog.Builder(a).setTitle(text.get(i))
                    .setMessage("请先核对麦田。继续后会查询电脑进度，尚未送达的原片会继续传输并公开发布到已开启的平台。")
                    .setNegativeButton("保持暂停",null).setPositiveButton("确认继续",(x,y)->{
                        try {
                            job.remove("paused");
                            job.put("finished",false).put("message","等待连接电脑");
                            if(!Link.prefs(a).edit().putString(Transfer.JOB+id,job.toString()).commit())
                                throw new JSONException("存储失败");
                            Transfer.resume(a);
                        } catch(JSONException e) { a.toast("无法继续，请检查手机存储空间"); }
                    }).show();
            }).setNegativeButton("返回",null).show();
    }
    private void clean() {
        new AlertDialog.Builder(a).setMessage("只清理应用内已全部发布的视频副本。手机相册、电脑原片和发送记录都会保留。")
                .setNegativeButton("保留",null).setPositiveButton("清理",(x,y)->{
                    int count=0;
                    for(String id:Transfer.jobs(a)) if("done".equals(Transfer.read(a,id).optString("state"))
                            && Transfer.file(a,id).delete()) count++;
                    a.toast("已清理 "+count+" 条原片");
                }).show();
    }
}
