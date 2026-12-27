package cn.yaojin.camera;

import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.text.format.DateFormat;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import static cn.yaojin.camera.CameraActivity.*;
import static cn.yaojin.camera.HistoryViews.*;

final class HistoryList extends BaseAdapter {
    private static final String[] TABS={"全部","进行中","需处理","已发布"};
    private static final String[] EMPTY={"暂无发送记录\n录制或选择视频后，点「发送」","没有正在进行的任务",
            "没有需要处理的记录","还没有已发布的视频"};
    private final HistoryViews ui;
    private HistoryCovers covers;
    private final ListView list;
    private final TextView empty;
    private final TextView[] tabs=new TextView[TABS.length];
    private final View[] bars=new View[TABS.length];
    private final List<HistoryItem> shown=new ArrayList<>();
    private final Collection<HistoryItem> all;
    private final boolean compact;
    private final int currentYear=Calendar.getInstance().get(Calendar.YEAR);
    private int filter;

    HistoryList(HistoryViews ui,LinearLayout page,Collection<HistoryItem> all,Consumer<HistoryItem> open) {
        this.ui=ui;
        this.all=all;
        CameraActivity a=ui.a;
        compact=a.getResources().getConfiguration().screenWidthDp<350 ||
                a.getResources().getConfiguration().fontScale>1.15f;
        covers=new HistoryCovers(a);
        LinearLayout strip=ui.box(false);
        strip.setPadding(ui.dp(6),0,ui.dp(6),0);
        page.addView(strip,MATCH,WRAP);
        for(int i=0;i<TABS.length;i++) {
            int index=i;
            LinearLayout cell=ui.box(true);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            tabs[i]=ui.line(TABS[i],14,DIM,false);
            tabs[i].setPadding(ui.dp(4),0,ui.dp(4),0);
            tabs[i].setGravity(Gravity.CENTER);
            a.fitText(tabs[i],1);
            cell.addView(tabs[i],MATCH,ui.dp(46));
            bars[i]=new View(a);
            cell.addView(bars[i],ui.dp(28),ui.dp(3));
            ui.tap(cell,()->{
                filter=index;
                refresh();
                listTop();
            });
            strip.addView(cell,ui.stretch());
        }
        ui.divider(page);
        list=new ListView(a);
        list.setDivider(new ColorDrawable(LINE));
        list.setDividerHeight(Math.max(1,a.dp(.5f)));
        list.setSelector(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x24ffffff),
                null,new ColorDrawable(WHITE)));
        list.setOnItemClickListener((parent,v,position,id)->open.accept(getItem(position)));
        list.setAdapter(this);
        empty=ui.text("正在读取记录…",15,DIM,false);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(ui.dp(8),1);
        page.addView(empty,MATCH,MATCH);
        page.addView(list,MATCH,MATCH);
        list.setEmptyView(empty);
    }
    private void listTop() { list.setSelection(0); }

    void refresh() {
        int[] counts=new int[TABS.length];
        shown.clear();
        for(HistoryItem item:all) {
            counts[item.group]++;
            if(filter==HistoryItem.ALL || filter==item.group) shown.add(item);
        }
        counts[0]=all.size();
        for(int i=0;i<TABS.length;i++) {
            boolean active=filter==i;
            String title=TABS[i]+(!compact && counts[i]>0?" "+counts[i]:"");
            if(!title.contentEquals(tabs[i].getText())) tabs[i].setText(title);
            tabs[i].setTextColor(active?GOLD:DIM);
            View cell=(View)tabs[i].getParent();
            cell.setSelected(active);
            cell.setContentDescription(TABS[i]+"，"+counts[i]+" 条");
            bars[i].setBackgroundColor(active?GOLD:0);
        }
        empty.setText(EMPTY[filter]);
        notifyDataSetChanged();
    }
    void close() { covers.close(); }
    void clearCovers() {
        covers.close();
        covers=new HistoryCovers(ui.a);
        list.invalidateViews();
    }

    @Override public int getCount() { return shown.size(); }
    @Override public HistoryItem getItem(int i) { return shown.get(i); }
    @Override public long getItemId(int i) { return Long.parseLong(getItem(i).id); }
    @Override public boolean hasStableIds() { return true; }
    @Override public View getView(int position,View convert,ViewGroup parent) {
        Row row=convert==null?new Row():(Row)convert;
        row.bind(getItem(position));
        return row;
    }

    private final class Row extends LinearLayout {
        private final ImageView image;
        private final TextView duration, date, status, summary;
        private final ProgressBar progress;
        private HistoryItem bound;
        private HistoryCovers source;
        private Future<?> loading;

        Row() {
            super(ui.a);
            CameraActivity a=ui.a;
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(ui.dp(16),ui.dp(14),ui.dp(12),ui.dp(14));
            FrameLayout thumb=new FrameLayout(a);
            thumb.setBackground(a.pill(PANEL,8));
            thumb.setClipToOutline(true);
            thumb.addView(ui.icon(Mark.VIDEO,0xff70818f),MATCH,MATCH);
            image=new ImageView(a);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.addView(image,MATCH,MATCH);
            duration=ui.line("",11,WHITE,true);
            duration.setBackground(a.pill(0xbd000000,4));
            duration.setPadding(ui.dp(4),ui.dp(1),ui.dp(4),ui.dp(1));
            duration.setGravity(Gravity.CENTER);
            a.fitText(duration,1);
            FrameLayout.LayoutParams clock=new FrameLayout.LayoutParams(WRAP,ui.dp(18),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            clock.bottomMargin=ui.dp(4);
            thumb.addView(duration,clock);
            addView(thumb,ui.dp(56),ui.dp(72));

            LinearLayout info=ui.box(true);
            info.setPadding(ui.dp(14),0,ui.dp(6),0);
            addView(info,ui.stretch());
            LinearLayout heading=ui.box(compact);
            date=ui.line("",16,WHITE,true);
            status=ui.line("",13,GREEN,true);
            a.fitText(date,1);
            a.fitText(status,1);
            heading.addView(date,compact?new LayoutParams(MATCH,WRAP):ui.stretch());
            status.setPadding(compact?0:ui.dp(5),compact?ui.dp(3):0,0,0);
            heading.addView(status,WRAP,WRAP);
            info.addView(heading,MATCH,WRAP);
            summary=ui.line("",13,DIM,false);
            summary.setMaxLines(2);
            summary.setPadding(0,ui.dp(7),0,0);
            info.addView(summary,MATCH,WRAP);
            progress=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
            progress.setProgressTintList(ColorStateList.valueOf(GOLD));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
            LayoutParams track=new LayoutParams(MATCH,ui.dp(7));
            track.topMargin=ui.dp(6);
            info.addView(progress,track);
            addView(ui.icon(Mark.NEXT,0xff8594a2),ui.dp(16),ui.dp(24));
        }
        void bind(HistoryItem item) {
            if(bound==item && source==covers) return;
            if(source!=covers || bound==null || !bound.id.equals(item.id)) {
                source=covers;
                if(loading!=null) loading.cancel(false);
                image.setImageDrawable(null);
                duration.setVisibility(GONE);
                Calendar sent=Calendar.getInstance();
                sent.setTimeInMillis(Long.parseLong(item.id));
                String format=sent.get(Calendar.YEAR)==currentYear?"MM月dd日  HH:mm":"yyyy/MM/dd  HH:mm";
                date.setText(DateFormat.format(format,sent));
                bound=item;
                loading=covers.load(item.id,cover->{
                    if(!bound.id.equals(item.id)) return;
                    image.setImageBitmap(cover.image);
                    duration.setText(cover.duration);
                    ui.a.visible(duration,!cover.duration.isEmpty());
                });
            }
            bound=item;
            status.setText(item.status);
            status.setTextColor(color(item.group));
            summary.setText(item.summary);
            ui.a.visible(progress,item.percent>=0);
            if(item.percent>=0) progress.setProgress(item.percent);
        }
    }
}
