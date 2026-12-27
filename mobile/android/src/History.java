package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.text.format.DateFormat;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

import static cn.yaojin.camera.CameraActivity.*;
import static cn.yaojin.camera.HistoryViews.*;

/** Live history. Inspecting a receipt never submits a video or unpauses a backup. */
final class History {
    private final CameraActivity a;
    private final HistoryViews ui;
    private final Dialog dialog;
    private final HistoryList list;
    private final TextView connection;
    private final Map<String,HistoryItem> items=new TreeMap<>(Collections.reverseOrder());
    private final Set<String> changed=new HashSet<>();
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Thread receipts;
    private HistorySheet sheet;
    private boolean checking, cleaning, pairOnReturn;
    private String focus;

    History(CameraActivity a,Runnable returnToRecording,String focus) {
        this.a=a;
        this.focus=focus;
        ui=new HistoryViews(a);
        LinearLayout page=ui.box(true);
        dialog=ui.screen(page,false);
        LinearLayout header=ui.box(false);
        header.setMinimumHeight(ui.dp(58));
        header.setPadding(ui.dp(4),0,ui.dp(4),0);
        page.addView(header,MATCH,WRAP);
        header.addView(ui.iconButton(Mark.BACK,"返回",dialog::dismiss));
        TextView title=ui.line("发送记录",20,WHITE,true);
        a.fitText(title,1);
        header.addView(title,ui.stretch());
        connection=ui.button(Link.paired(a)?"检查连接":"连接电脑",GOLD,this::check);
        header.addView(connection,ui.dp(84),WRAP);
        header.addView(ui.iconButton(Mark.MORE,"更多操作",this::options));
        if(returnToRecording!=null) {
            TextView back=ui.button("返回录制草稿",GOLD,dialog::dismiss);
            back.setBackgroundColor(PANEL);
            page.addView(back,MATCH,WRAP);
        }
        list=new HistoryList(ui,page,items.values(),this::details);
        receipts=new Thread(()->{
            try { Transfer.refreshReceipts(a.getApplicationContext()); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            catch(Exception e) {
                a.main.post(()->{ if(visible()) a.toast("暂时无法核对发布结果，已保留上次记录"); });
            }
        },"yaojin-receipts");
        dialog.setOnDismissListener(d->{
            Link.prefs(a).unregisterOnSharedPreferenceChangeListener(listener);
            a.main.removeCallbacks(reload);
            reader.shutdownNow();
            list.close();
            receipts.interrupt();
            a.openHistory=null;
            if(a.isDestroyed() || a.isFinishing()) return;
            if(returnToRecording!=null) returnToRecording.run();
            if(pairOnReturn) a.pair();
        });
        dialog.show();
        Link.prefs(a).registerOnSharedPreferenceChangeListener(listener);
        reader.execute(()->read(Transfer.jobs(a)));
        if(Link.paired(a)) receipts.start();
    }
    private boolean visible() { return dialog.isShowing() && !a.isDestroyed() && !a.isFinishing(); }

    void close() {
        if(sheet!=null) sheet.dismiss();
        dialog.dismiss();
    }
    void pausePlayback() {
        if(sheet!=null) sheet.pausePlayback();
    }

    // Coalesce bursts of chunk acknowledgements. Unchanged rows keep their covers and scroll position.
    private final SharedPreferences.OnSharedPreferenceChangeListener listener=(prefs,key)->{
        if(key==null || !key.startsWith(Transfer.JOB) || !visible()) return;
        String id=key.substring(Transfer.JOB.length());
        if(!id.matches("[0-9]{1,18}")) return;
        if(changed.isEmpty()) scheduleReload();
        changed.add(id);
    };
    private void scheduleReload() { a.main.postDelayed(reload,250); }
    private final Runnable reload=()->{
        List<String> ids=new ArrayList<>(changed);
        changed.clear();
        reader.execute(()->read(ids));
    };
    private void read(List<String> ids) {
        Map<String,HistoryItem> updates=new HashMap<>();
        for(String id:ids) {
            if(Thread.currentThread().isInterrupted()) return;
            updates.put(id,new HistoryItem(id,Transfer.read(a,id)));
        }
        a.main.post(()->{
            if(!visible()) return;
            items.putAll(updates);
            list.refresh();
            if(sheet!=null && updates.containsKey(sheet.id)) sheet.bind(items.get(sheet.id));
            if(focus!=null) {
                HistoryItem match=items.get(focus);
                focus=null;
                if(match!=null && sheet==null) details(match);
            }
        });
    }
    private void details(HistoryItem item) {
        if(sheet!=null) return;
        sheet=new HistorySheet(ui,item,this::resumeBackup,this::retry,()->sheet=null);
    }

    private void options() {
        ArrayList<String> labels=new ArrayList<>();
        ArrayList<Runnable> actions=new ArrayList<>();
        if(Link.paired(a)) {
            for(HistoryItem item:items.values()) if(item.canResume) {
                labels.add("继续传输");
                actions.add(this::retry);
                break;
            }
            labels.add("打开 Tailscale");
            actions.add(this::tailscale);
        }
        labels.add("清理已发布原片");
        actions.add(this::clean);
        new AlertDialog.Builder(a).setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run())
                .setNegativeButton("取消",null).show();
    }
    private void check() {
        if(!Link.paired(a)) {
            pairOnReturn=true;
            dialog.dismiss();
            return;
        }
        if(checking) return;
        checking=true;
        connection.setText("检查中…");
        new Thread(()->{
            String text;
            try { text=Link.check(a); }
            catch(Exception e) { text=Link.problem(a,e); }
            String result=text;
            a.main.post(()->{
                checking=false;
                if(!visible()) return;
                connection.setText("检查连接");
                new AlertDialog.Builder(a).setTitle("电脑连接").setMessage(result)
                    .setPositiveButton("知道了",null).setNeutralButton("打开 Tailscale",(d,i)->tailscale()).show();
            });
        },"yaojin-ping").start();
    }
    private void tailscale() {
        Intent intent=a.getPackageManager().getLaunchIntentForPackage(Link.TAILSCALE);
        try {
            if(intent!=null) { a.startActivity(intent); return; }
        } catch(ActivityNotFoundException ignored) {}
        a.toast("请在手机上安装并打开 Tailscale");
    }
    private void retry() {
        if(!Link.paired(a)) { a.toast("请先连接电脑"); return; }
        Transfer.resume(a);
        a.toast("正在连接电脑，将从上次进度继续");
    }
    private void resumeBackup(String id) {
        if(!Link.paired(a)) { a.toast("请先连接电脑"); return; }
        new AlertDialog.Builder(a).setTitle("继续发送这条备份？")
            .setMessage(DateFormat.format("yyyy/MM/dd HH:mm:ss",Long.parseLong(id))+
                "\n请先核对麦田。继续后会查询电脑进度，尚未送达的原片会继续传输并公开发布到已开启的平台。")
            .setNegativeButton("保持暂停",null).setPositiveButton("确认继续",(d,i)->{
                JSONObject job=Transfer.read(a,id);
                if(!job.optBoolean("paused")) return;
                try {
                    job.remove("paused");
                    job.put("finished",false).put("message","等待连接电脑");
                    if(!Link.prefs(a).edit().putString(Transfer.JOB+id,job.toString()).commit())
                        throw new JSONException("存储失败");
                    Transfer.resume(a);
                } catch(JSONException e) { a.toast("无法继续，请检查手机存储空间"); }
            }).show();
    }
    private void clean() {
        if(cleaning) return;
        cleaning=true;
        reader.execute(()->{
            List<String> eligible=new ArrayList<>();
            long size=0;
            for(String id:Transfer.jobs(a)) {
                File file=Transfer.file(a,id);
                if(file.isFile() && new HistoryItem(id,Transfer.read(a,id)).canClean) {
                    eligible.add(id);
                    size+=file.length();
                }
            }
            String total=String.format(Locale.ROOT,"%.1f MB",size/1e6);
            a.main.post(()->{
                cleaning=false;
                if(!visible()) return;
                if(eligible.isEmpty()) { a.toast("没有可清理的已发布原片"); return; }
                new AlertDialog.Builder(a).setTitle("清理 "+eligible.size()+" 条原片，约 "+total+"？")
                    .setMessage("清理范围包括所有日期，不受当前筛选影响。只删除应用内已全部发布的视频副本。手机相册、电脑原片和发送记录都会保留。")
                    .setNegativeButton("保留",null).setPositiveButton("确认清理",(d,i)->removeCopies(eligible)).show();
            });
        });
    }
    private void removeCopies(List<String> eligible) {
        cleaning=true;
        reader.execute(()->{
            int count=0;
            // Never include clips that finished after the user saw the confirmation.
            for(String id:eligible) if(new HistoryItem(id,Transfer.read(a,id)).canClean
                    && Transfer.file(a,id).delete()) count++;
            String result="已清理 "+count+" 条原片"+(count<eligible.size()?"，其余已保留":"");
            a.main.post(()->{
                cleaning=false;
                if(visible()) {
                    list.clearCovers();
                    a.toast(result);
                }
            });
        });
    }
}
