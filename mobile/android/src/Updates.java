package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.net.Uri;
import java.text.SimpleDateFormat;
import java.util.*;

final class Updates {
    final CameraActivity a;
    final SharedPreferences prefs;
    final String version;
    final int code;
    private boolean checking, manual;
    private Releases pending;

    Updates(CameraActivity a) {
        this.a=a;
        prefs=a.getSharedPreferences("updates",Context.MODE_PRIVATE);
        try {
            PackageInfo info=a.getPackageManager().getPackageInfo(a.getPackageName(),0);
            code=info.versionCode;
            version=info.versionName;
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    private String day() {
        return code+"-"+new SimpleDateFormat("yyyyMMdd",Locale.ROOT).format(new Date());
    }
    void check(boolean user) {
        if(!"cn.yaojin.camera".equals(a.getPackageName())) return;
        if(user) {
            manual=true;
            a.toast("正在检查 GitHub 更新…");
        } else {
            long elapsed=System.currentTimeMillis()-prefs.getLong("attempt",0);
            if(day().equals(prefs.getString("checked","")) || (elapsed>=0 && elapsed<1800000 &&
                    prefs.getInt("attemptCode",0)==code)) return;
        }
        if(checking) return;
        checking=true;
        prefs.edit().putLong("attempt",System.currentTimeMillis()).putInt("attemptCode",code).apply();
        new Thread(()->{
            try {
                Releases next=Releases.latest(Releases.request(),code);
                a.main.post(()->finish(next,true));
            } catch(Exception e) { a.main.post(()->finish(null,false)); }
        },"yaojin-updates").start();
    }
    private void finish(Releases next,boolean success) {
        boolean requested=manual;
        checking=manual=false;
        if(a.isDestroyed() || a.isFinishing()) return;
        if(success) prefs.edit().putString("checked",day()).apply();
        if(next!=null && (requested || next.code!=prefs.getInt("skip",0))) {
            pending=next;
            manual=requested;
            offer();
        } else if(requested && a.resumed) {
            a.toast(success?"当前版本 "+version+"，暂无可下载的新版本":"暂时连不上 GitHub，请稍后再试");
        }
    }
    // Never cover a recording, pairing code, automatic draft preview or an existing dialog.
    void offer() {
        if(pending==null || !a.resumed || !a.hasWindowFocus() || a.lens.recording() ||
                a.busy || a.scanning || (!manual && (a.reviewing || Transfer.pending(a)))) return;
        Releases next=pending;
        pending=null;
        manual=false;
        show(next);
    }
    private void show(Releases next) {
        String intro="当前 "+version+"  →  "+next.name+"   ·   "+(next.bytes+1023)/1024+" KB";
        String message=intro+(next.notes.isEmpty()?"":"\n\n"+next.notes)+
                "\n\n从 GitHub 下载后，打开安装包并确认更新。请勿卸载，配对、原片和记录会保留。";
        if(Transfer.pending(a)) message+="\n建议等正在发送的视频传完再安装。";
        new AlertDialog.Builder(a).setTitle(a.getTitle()+"有新版本").setMessage(message)
                .setNegativeButton("稍后",null)
                .setNeutralButton("忽略此版",(d,i)->prefs.edit().putInt("skip",next.code).apply())
                .setPositiveButton("下载更新",(d,i)->downloadOptions(next)).show();
    }
    private void downloadOptions(Releases next) {
        new AlertDialog.Builder(a).setTitle("更新前备份")
                .setMessage("覆盖安装会保留现有数据。也可以先把配对、草稿、发送记录和本机原片保存为加密备份。")
                .setNegativeButton("取消",null)
                .setNeutralButton("直接下载",(d,i)->open(next))
                .setPositiveButton("先备份",(d,i)->a.backups.export(()->open(next))).show();
    }
    private void open(Releases next) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(next.download))); }
        catch(ActivityNotFoundException ex) {
            new AlertDialog.Builder(a).setTitle("请在浏览器中下载").setMessage(next.download)
                .setPositiveButton("复制链接",(d,i)->a.getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText(a.getTitle(),next.download))).show();
        }
    }
}
