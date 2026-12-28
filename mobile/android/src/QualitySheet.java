package cn.yaojin.camera;

import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import static cn.yaojin.camera.CameraActivity.*;
import static cn.yaojin.camera.HistoryViews.*;

/** Select before recording, or rebuild an existing gallery preview from the selected original. */
final class QualitySheet {
    private final HistoryViews ui;
    private final CameraActivity a;
    private final Dialog dialog;
    private final LinearLayout options;
    private final VideoQuality current;

    QualitySheet(CameraActivity activity) {
        a=activity;
        ui=new HistoryViews(a);
        String pickedMode=a.fromLocal?a.local.info().optString("mode"):"";
        current=a.fromLocal?(pickedMode.isEmpty()?null:VideoQuality.read(pickedMode)):a.quality();
        FrameLayout shade=new FrameLayout(a);
        dialog=ui.screen(shade,true);
        shade.setOnClickListener(v->dialog.dismiss());
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout sheet=ui.box(true);
        GradientDrawable panel=a.pill(PANEL,0);
        int r=a.dp(22);
        panel.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        sheet.setBackground(panel);
        sheet.setPadding(a.dp(18),a.dp(8),a.dp(18),a.dp(18));
        sheet.setClickable(true);
        FrameLayout.LayoutParams pos=new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM);
        pos.topMargin=a.dp(24);
        shade.addView(sheet,pos);
        LinearLayout bar=ui.box(false);
        bar.addView(ui.text("视频画质",20,WHITE,true),ui.stretch());
        bar.addView(ui.iconButton(Mark.CLOSE,"关闭画质选择",dialog::dismiss));
        sheet.addView(bar,MATCH,WRAP);
        ScrollView scroll=new ScrollView(a);
        sheet.addView(scroll,MATCH,WRAP);
        options=ui.box(true);
        scroll.addView(options);
        String note=a.fromLocal?"每次都用相册原件生成副本，原件不变。下次沿用你选的画质。":
                a.reviewing?"更改只影响下次录制或选片，当前草稿保持原样。":
                "拍摄时只录一份，想保留更多细节请选择高清。相册视频只处理副本。";
        TextView intro=ui.text(note,14,DIM,false);
        intro.setPadding(0,a.dp(2),0,a.dp(6));
        options.addView(intro,MATCH,WRAP);
        choice(VideoQuality.HD,"保留更多细节","约 61 MB/分钟");
        choice(VideoQuality.FAST,"日常口播推荐","约 20 MB/分钟");
        choice(VideoQuality.LITE,"网络慢时更省流量","约 10 MB/分钟");
        TextView hint=ui.text("大小按录制估算。镜头不支持时会选相近的分辨率。相册原片够小时会跳过压缩。以预览为准。",12,DIM,false);
        hint.setPadding(0,a.dp(14),0,0);
        options.addView(hint,MATCH,WRAP);
        dialog.show();
    }

    private void choice(VideoQuality mode,String use,String amount) {
        boolean active=current==mode;
        LinearLayout row=ui.box(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(a.dp(78));
        row.setPadding(a.dp(14),a.dp(12),a.dp(14),a.dp(12));
        GradientDrawable bg=a.pill(active?0xff38342a:0xff232d37,14);
        if(active) bg.setStroke(a.dp(1),GOLD);
        row.setBackground(bg);
        LinearLayout labels=ui.box(true);
        String title=mode.label+"  "+mode.side+"P";
        labels.addView(ui.text(title,17,active?GOLD:WHITE,true),MATCH,WRAP);
        TextView detail=ui.text(use,13,DIM,false);
        detail.setPadding(0,a.dp(4),0,0);
        labels.addView(detail,MATCH,WRAP);
        row.addView(labels,ui.stretch());
        LinearLayout right=ui.box(true);
        if(active) {
            TextView selected=ui.text("已选择",12,GOLD,true);
            selected.setGravity(Gravity.RIGHT);
            selected.setPadding(0,0,0,a.dp(4));
            right.addView(selected,MATCH,WRAP);
        }
        TextView estimate=ui.text(amount,13,active?GOLD:DIM,false);
        estimate.setGravity(Gravity.RIGHT);
        a.fitText(estimate,1);
        right.addView(estimate,MATCH,a.dp(22));
        row.addView(right,a.dp(112),WRAP);
        row.setSelected(active);
        row.setContentDescription(title+"，"+use+"，"+amount+(active?"，已选择":""));
        ui.tap(row,()->{
            dialog.dismiss();
            if(!active) a.applyQuality(mode);
        });
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MATCH,WRAP);
        p.topMargin=a.dp(10);
        options.addView(row,p);
    }
}
