package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.text.InputType;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** The Android document picker owns the destination. No broad storage access or GitHub upload. */
final class Backups {
    private static final int WRITE=71, READ=72;
    private final CameraActivity a;
    private Runnable afterExport;
    Backups(CameraActivity a) { this.a=a; }

    private void pick(Intent intent,int request) {
        try { a.startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE),request); }
        catch(ActivityNotFoundException ex) { a.toast("请先启用系统文件管理器"); }
    }
    void export(Runnable next) {
        afterExport=next;
        String stamp=android.text.format.DateFormat.format("yyyyMMdd-HHmm",new Date()).toString();
        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE,a.getTitle()+"-"+stamp+".yjb"),WRITE);
    }
    void restore() {
        new AlertDialog.Builder(a).setTitle("从备份恢复")
            .setMessage("只选择你自己的备份。保留手机上已有的配对、草稿和同一条发送记录。恢复的待发视频会暂停，不会自动发布。")
            .setNegativeButton("取消",null)
            .setPositiveButton("选择备份",(d,i)->pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"),READ))
            .show();
    }
    private EditText password(String hint) {
        EditText input=new EditText(a);
        input.setHint(hint);
        input.setTextSize(15);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        return input;
    }
    void result(int request,int result,Intent data) {
        if(request!=WRITE && request!=READ) return;
        boolean save=request==WRITE;
        Runnable next=save?afterExport:null;
        afterExport=null;
        if(result!=Activity.RESULT_OK || data==null || data.getData()==null) return;
        Uri uri=data.getData();
        if(!"content".equals(uri.getScheme())) { a.toast("请选择系统文件管理器中的文件"); return; }
        LinearLayout panel=new LinearLayout(a);
        panel.setPadding(a.dp(22),a.dp(12),a.dp(22),0);
        panel.setOrientation(LinearLayout.VERTICAL);
        EditText first=password(save?"至少 8 位，建议用长密码":"备份密码");
        EditText second=password("再输入一次密码");
        panel.addView(first);
        if(save) panel.addView(second);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(save?"设置备份密码":"输入备份密码")
            .setMessage(save?"备份包含电脑配对、发送记录、草稿和本机保存的所有原片。请记住密码，忘记后无法找回。"
                    :"校验通过后才会添加缺少的数据，原有内容会保留。")
            .setView(panel).setNegativeButton("取消",null).setPositiveButton(save?"开始备份":"恢复",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(first.length()<8) { first.setError("请输入至少 8 位密码"); return; }
            if(save && !android.text.TextUtils.equals(first.getText(),second.getText())) {
                second.setError("两次密码不一致"); return;
            }
            char[] key=new char[first.length()];
            first.getText().getChars(0,key.length,key,0);
            first.getText().clear(); second.getText().clear();
            dialog.dismiss();
            run(save,uri,key,next);
        });
    }
    private void run(boolean save,Uri uri,char[] password,Runnable next) {
        AlertDialog progress=new AlertDialog.Builder(a).setTitle(save?"正在加密备份":"正在校验并恢复")
            .setMessage("请保持应用打开。原片越多，需要的时间越长。").setCancelable(false).show();
        progress.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(()->{
            try {
                String summary=save?write(uri,password):read(uri,password);
                a.main.post(()->{
                    if(a.isDestroyed() || a.isFinishing()) return;
                    progress.dismiss();
                    if(!save) a.refreshDraft();
                    new AlertDialog.Builder(a).setTitle(save?"备份完成":"恢复完成").setMessage(summary)
                        .setPositiveButton(next==null?"知道了":"继续下载",(d,i)->{if(next!=null) next.run();})
                        .show();
                });
            } catch(Exception e) {
                a.main.post(()->{
                    if(a.isDestroyed() || a.isFinishing()) return;
                    progress.dismiss();
                    String message=save?"备份未完成，请检查保存位置和可用空间。请勿使用未完成的文件。":
                            "恢复失败，请检查密码、备份文件和手机可用空间。";
                    new AlertDialog.Builder(a).setTitle(save?"未能备份":"未能恢复").setMessage(message)
                        .setPositiveButton("知道了",null).show();
                });
            } finally { Arrays.fill(password,'\0'); }
        },"yaojin-backup").start();
    }
    private String write(Uri uri,char[] password) throws Exception {
        SharedPreferences p=Link.prefs(a);
        JSONObject data=new JSONObject(), jobs=new JSONObject();
        for(String id:Transfer.jobs(a)) jobs.put(id,Transfer.read(a,id));
        data.put("jobs",jobs);
        String sourceHash=a.local.original();
        if(!sourceHash.isEmpty()) data.put(VideoImport.PICKED_SOURCE,sourceHash)
                .put(VideoInfo.PICKED,a.local.info());
        if(Link.paired(a)) for(String s:new String[]{"host","pin","token"}) data.put(s,p.getString(s,""));
        try(OutputStream out=a.getContentResolver().openOutputStream(uri,"wt")) {
            if(out==null) throw new IOException();
            BackupFile.write(out,password,data,a.getFilesDir());
        }
        a.getSharedPreferences("updates",Context.MODE_PRIVATE).edit().putLong("backup",System.currentTimeMillis()).apply();
        return "已加密保存 "+jobs.length()+" 条发送记录、"+data.getJSONArray("media").length()+
               " 个视频文件。请把备份和密码分开保管。";
    }
    private String read(Uri uri,char[] password) throws Exception {
        File stage=new File(a.getCacheDir(),"restore-"+UUID.randomUUID());
        if(!stage.mkdir()) throw new IOException();
        try {
            JSONObject data;
            try(InputStream in=a.getContentResolver().openInputStream(uri)) {
                if(in==null) throw new IOException();
                data=BackupFile.read(in,password,stage);
            }
            return merge(data,stage);
        } finally {
            File[] files=stage.listFiles();
            if(files!=null) for(File file:files) file.delete();
            stage.delete();
        }
    }
    private String merge(JSONObject data,File stage) throws Exception {
        SharedPreferences p=Link.prefs(a);
        SharedPreferences.Editor editor=p.edit();
        JSONObject jobs=data.getJSONObject("jobs");
        List<File> move=new ArrayList<>(), added=new ArrayList<>();
        List<String> keys=new ArrayList<>();
        int count=0, paused=0, kept=0;
        if(data.has("token") && !Link.paired(a)) {
            String token=data.getString("token");
            if(!token.matches("[A-Za-z0-9_-]{43}")) throw new IOException();
            new Link(data.getString("host"),data.getString("pin"),token);
            for(String s:new String[]{"host","pin","token"}) {
                keys.add(s);
                editor.putString(s,data.getString(s));
            }
        }
        for(File preview:new File[]{a.draft,a.local.picked}) {
            if(new File(stage,preview.getName()).exists()) {
                if(preview.exists()) kept++; else move.add(preview);
            }
        }
        for(String id:BackupFile.ids(jobs)) {
            String key=Transfer.JOB+id;
            File source=new File(stage,id+".mp4"), dest=Transfer.file(a,id);
            JSONObject job=jobs.getJSONObject(id);
            if(p.contains(key) || dest.exists()) {
                // A user may have cleaned a published original and now want its local copy back.
                JSONObject local=Transfer.read(a,id);
                if(source.exists() && !dest.exists() && "done".equals(local.optString("state"))
                        && local.has("sha") && local.getString("sha").equals(job.optString("sha"))) move.add(dest);
                else kept++;
                continue;
            }
            if(!job.optBoolean("finished") || job.optBoolean("paused")) {
                job.put("finished",true).put("paused",true).put("message","已恢复，等待你确认是否继续");
                paused++;
            }
            if(source.exists()) move.add(dest);
            keys.add(key);
            editor.putString(key,job.toString());
            count++;
        }
        try {
            for(File dest:move) {
                if(dest.exists() || !new File(stage,dest.getName()).renameTo(dest)) throw new IOException();
                added.add(dest);
            }
            if(added.contains(a.local.picked)) {
                keys.add(VideoImport.PICKED_SOURCE);
                keys.add(VideoInfo.PICKED);
                editor.putString(VideoImport.PICKED_SOURCE,VideoImport.sourceTag(
                        a.local.picked,data.optString(VideoImport.PICKED_SOURCE)));
                JSONObject info=data.optJSONObject(VideoInfo.PICKED);
                editor.putString(VideoInfo.PICKED,info==null?"{}":info.toString());
            }
            if(!editor.commit()) {
                SharedPreferences.Editor rollback=p.edit();
                for(String key:keys) rollback.remove(key);
                rollback.commit();
                throw new IOException();
            }
        } catch(IOException e) {
            for(File file:added) file.delete();
            throw e;
        }
        return "新增 "+count+" 条记录、"+added.size()+" 个视频，保留已有内容 "+kept+" 项。"+
            (paused>0?"\n有 "+paused+" 条已暂停。请先核对发布情况，再从「发送记录」选择继续。":"")+
            "\n恢复后可在「电脑连接」里检查配对。";
    }
}
