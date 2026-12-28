package cn.yaojin.camera;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.format.DateFormat;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import java.util.function.Consumer;

import static cn.yaojin.camera.CameraActivity.*;
import static cn.yaojin.camera.HistoryViews.*;

/** One record at a time. The underlying list, filter and scroll position stay mounted. */
final class HistorySheet {
    final String id;
    private final HistoryViews ui;
    private final CameraActivity a;
    private final Dialog dialog;
    private final TextView status, message, transfer, updated, resume, backup;
    private final ProgressBar progress;
    private final LinearLayout platforms;
    private Dialog player;
    private VideoView video;

    HistorySheet(HistoryViews ui,HistoryItem item,Consumer<String> restore,Runnable retry,Runnable onClose) {
        this.ui=ui;
        a=ui.a;
        id=item.id;
        FrameLayout shade=new FrameLayout(a);
        dialog=ui.screen(shade,true);
        dialog.setOnDismissListener(d->onClose.run());
        shade.setOnClickListener(v->dismiss());
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout sheet=ui.box(true);
        sheet.setClickable(true);
        GradientDrawable bg=a.pill(PANEL,0);
        int r=ui.dp(22);
        bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        sheet.setBackground(bg);
        sheet.setPadding(ui.dp(20),ui.dp(10),ui.dp(20),ui.dp(20));
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM);
        params.topMargin=ui.dp(24);
        shade.addView(sheet,params);
        LinearLayout header=ui.box(false);
        TextView date=ui.line(DateFormat.format("yyyy年M月d日  HH:mm:ss",Long.parseLong(id)).toString(),18,WHITE,true);
        a.fitText(date,1);
        header.addView(date,ui.stretch());
        header.addView(ui.iconButton(Mark.CLOSE,"关闭详情",this::dismiss));
        sheet.addView(header,MATCH,WRAP);
        ScrollView scroll=new ScrollView(a);
        sheet.addView(scroll,MATCH,WRAP);
        LinearLayout content=ui.box(true);
        scroll.addView(content);
        LinearLayout headline=ui.box(false);
        status=ui.text("",16,WHITE,true);
        status.setPadding(0,ui.dp(6),0,ui.dp(6));
        headline.addView(status,ui.stretch());
        if(Transfer.file(a,id).isFile()) {
            TextView preview=ui.button(item.local?"播放副本":"播放原片",GOLD,this::play);
            headline.addView(preview,ui.dp(86),WRAP);
        }
        content.addView(headline,MATCH,WRAP);
        message=ui.text("",15,WHITE,false);
        message.setLineSpacing(ui.dp(3),1);
        content.addView(message);
        progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(ColorStateList.valueOf(GOLD));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xff414c54));
        content.addView(progress,MATCH,ui.dp(16));
        transfer=ui.text("",14,DIM,false);
        transfer.setPadding(0,ui.dp(6),0,0);
        content.addView(transfer);
        updated=ui.text("",13,DIM,false);
        updated.setPadding(0,ui.dp(8),0,0);
        content.addView(updated);
        platforms=ui.box(true);
        platforms.setPadding(0,ui.dp(14),0,0);
        content.addView(platforms,MATCH,WRAP);
        resume=ui.button("继续传输",GOLD,retry);
        backup=ui.button("继续发送这条备份",GOLD,()->restore.accept(id));
        for(TextView button:new TextView[]{resume,backup}) {
            button.setBackground(a.pill(0xff303b44,12));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MATCH,WRAP);
            p.topMargin=ui.dp(16);
            content.addView(button,p);
        }
        bind(item);
        dialog.show();
    }

    void dismiss() {
        if(player!=null) player.dismiss();
        dialog.dismiss();
    }
    void pausePlayback() {
        if(video!=null) video.pause();
    }
    private void play() {
        if(player!=null) return;
        LinearLayout page=ui.box(true);
        page.setBackgroundColor(INK);
        player=ui.screen(page,false);
        LinearLayout bar=ui.box(false);
        bar.addView(ui.iconButton(Mark.BACK,"返回详情",player::dismiss));
        bar.addView(ui.text("视频预览",18,WHITE,true));
        page.addView(bar,MATCH,ui.dp(54));
        FrameLayout frame=new FrameLayout(a);
        frame.setBackgroundColor(0xff000000);
        video=new VideoView(a);
        frame.addView(video,new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER));
        page.addView(frame,new LinearLayout.LayoutParams(MATCH,0,1));
        PreviewBar controls=new PreviewBar(a,video);
        page.addView(controls,MATCH,ui.dp(60));
        frame.setOnClickListener(v->controls.toggle());
        video.setOnPreparedListener(mp->{
            controls.reset(mp.getDuration());
            if(a.resumed && video!=null) video.start();
        });
        video.setOnCompletionListener(mp->{ mp.seekTo(1); controls.tick(); });
        video.setOnErrorListener((mp,what,extra)->{
            a.toast("无法播放手机上的原片，发送记录仍会保留");
            if(player!=null) player.dismiss();
            return true;
        });
        Runnable tick=new Runnable() {
            @Override public void run() {
                controls.tick();
                a.main.postDelayed(this,300);
            }
        };
        player.setOnDismissListener(d->{
            a.main.removeCallbacks(tick);
            video.stopPlayback();
            video=null;
            player=null;
        });
        player.show();
        video.setVideoPath(Transfer.file(a,id).getPath());
        tick.run();
    }

    void bind(HistoryItem item) {
        status.setTextColor(color(item.group));
        boolean complete=item.group==HistoryItem.DONE;
        status.setText(complete && item.published>0?item.published+" 个平台已发布":item.status);
        message.setText(item.message);
        a.visible(message,!complete && !item.message.equals(item.status) &&
                !(item.percent>=0 && item.message.startsWith("上传中")));
        a.visible(progress,item.percent>=0);
        if(item.percent>=0) progress.setProgress(item.percent);
        String info=item.progressText;
        if(!item.canResume && item.total>0) info=(item.local?"本地上传 · ":"")+
                String.format(Locale.ROOT,"%.2f MB",item.total/1e6);
        if(!item.videoDetails.isEmpty()) info+=(info.isEmpty()?"":"\n")+item.videoDetails;
        transfer.setText(info);
        a.visible(transfer,!info.isEmpty() && !info.equals(item.message));
        a.visible(updated,item.updated>0 && !complete);
        updated.setText("更新于 "+DateFormat.format("MM/dd HH:mm:ss",item.updated));
        a.visible(resume,item.canResume && Link.paired(a));
        a.visible(backup,item.paused);
        platforms.removeAllViews();
        for(HistoryItem.Platform p:item.platforms) addPlatform(p);
        a.visible(platforms,!item.platforms.isEmpty());
    }
    private void addPlatform(HistoryItem.Platform p) {
        ui.divider(platforms);
        LinearLayout row=ui.box(false);
        row.setMinimumHeight(ui.dp(72));
        row.setPadding(0,ui.dp(8),0,ui.dp(8));
        LinearLayout labels=ui.box(true);
        TextView name=ui.text(p.name,16,WHITE,true);
        TextView label=ui.text(p.label,13,p.published?GREEN:p.needsUser?CORAL:DIM,false);
        label.setPadding(0,ui.dp(3),0,0);
        labels.addView(name);
        labels.addView(label);
        row.addView(labels,ui.stretch());
        if(!p.url.isEmpty()) {
            TextView copy=ui.button("复制链接",DIM,()->copy(p));
            copy.setContentDescription("复制"+p.name+"链接");
            row.addView(copy,ui.dp(78),WRAP);
            LinearLayout open=ui.box(false);
            open.setGravity(Gravity.CENTER);
            open.setContentDescription("查看"+p.name+"作品");
            TextView view=ui.line("查看",14,GOLD,true);
            a.fitText(view,1);
            view.setGravity(Gravity.CENTER);
            open.addView(view,ui.dp(37),WRAP);
            open.addView(ui.icon(Mark.OPEN,GOLD),ui.dp(16),ui.dp(16));
            ui.tap(open,()->open(p));
            row.addView(open,ui.dp(68),ui.dp(48));
        } else if(p.published) {
            row.addView(ui.text("暂无链接",13,DIM,false));
        }
        platforms.addView(row,MATCH,WRAP);
    }
    private void copy(HistoryItem.Platform p) {
        a.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(p.name,p.url));
        if(Build.VERSION.SDK_INT<33) a.toast("已复制"+p.name+"链接");
    }
    private void open(HistoryItem.Platform p) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(p.url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch(ActivityNotFoundException | SecurityException e) {
            a.toast("没有可打开链接的应用，请点「复制链接」");
        }
    }
}
