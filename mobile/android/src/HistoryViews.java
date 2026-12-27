package cn.yaojin.camera;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Build;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import static cn.yaojin.camera.CameraActivity.*;

/** Common controls for the full-screen history and the receipt sheet. */
final class HistoryViews {
    static final int PANEL=0xff192129, LINE=0xff273039, GREEN=0xff7bdfb4, CORAL=0xffff9988;
    static final int MATCH=-1, WRAP=-2;
    final CameraActivity a;

    HistoryViews(CameraActivity a) { this.a=a; }

    int dp(int x) { return a.dp(x); }

    static int color(int group) {
        return group==HistoryItem.DONE?GREEN:group==HistoryItem.ATTENTION?CORAL:GOLD;
    }

    Dialog screen(View root,boolean overlay) {
        Dialog d=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
        Window w=d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(overlay?Color.TRANSPARENT:INK));
        if(overlay) {
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(.60f);
        }
        if(Build.VERSION.SDK_INT>=30) {
            w.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,in)->{
                Insets s=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(s.left,s.top,s.right,s.bottom);
                return in;
            });
        }
        d.setContentView(root);
        w.setLayout(MATCH,MATCH);
        return d;
    }

    LinearLayout box(boolean vertical) {
        LinearLayout box=new LinearLayout(a);
        box.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        if(!vertical) box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }
    LinearLayout.LayoutParams stretch() { return new LinearLayout.LayoutParams(0,WRAP,1); }

    TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(a);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if(bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    TextView line(String value,int size,int color,boolean bold) {
        TextView t=text(value,size,color,bold);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }
    void divider(LinearLayout parent) {
        View v=new View(a);
        v.setBackgroundColor(LINE);
        parent.addView(v,MATCH,Math.max(1,a.dp(.6f)));
    }
    void tap(View v,Runnable action) {
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x32ffffff),null,a.pill(WHITE,10)));
        v.setFocusable(true);
        v.setOnClickListener(view->action.run());
    }
    TextView button(String label,int fg,Runnable action) {
        TextView t=line(label,14,fg,true);
        t.setMinHeight(dp(48));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8),0,dp(8),0);
        a.fitText(t,1);
        tap(t,action);
        return t;
    }

    enum Mark { BACK, MORE, CLOSE, NEXT, VIDEO, OPEN, COPY }

    View icon(Mark mark,int color) {
        return new View(a) {
            final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
            final Path path=new Path();
            {
                pen.setColor(color);
                pen.setStrokeWidth(1.9f);
                pen.setStrokeCap(Paint.Cap.ROUND);
                pen.setStrokeJoin(Paint.Join.ROUND);
                pen.setStyle(Paint.Style.STROKE);
                switch(mark) {
                    case BACK:
                        path.moveTo(20,12);path.lineTo(4,12);
                        path.moveTo(11,5);path.lineTo(4,12);path.lineTo(11,19);break;
                    case NEXT:
                        path.moveTo(9,6);path.lineTo(15,12);path.lineTo(9,18);break;
                    case CLOSE:
                        path.moveTo(6,6);path.lineTo(18,18);path.moveTo(18,6);path.lineTo(6,18);break;
                    case MORE:
                        pen.setStyle(Paint.Style.FILL);
                        for(int y=5;y<=19;y+=7) path.addCircle(12,y,1.9f,Path.Direction.CW);
                        break;
                    case VIDEO:
                        path.addRoundRect(2,4,22,20,3,3,Path.Direction.CW);
                        path.moveTo(10,9);path.lineTo(15,12);path.lineTo(10,15);path.close();break;
                    case OPEN:
                        path.moveTo(5,19);path.lineTo(19,5);path.lineTo(19,16);
                        path.moveTo(8,5);path.lineTo(19,5);break;
                    case COPY:
                        path.addRoundRect(8,8,20,21,2,2,Path.Direction.CW);
                        path.moveTo(4,16);path.lineTo(4,5);path.quadTo(4,3,6,3);path.lineTo(15,3);break;
                }
            }
            @Override protected void onDraw(Canvas c) {
                float size=Math.min(dp(24),Math.min(getWidth(),getHeight()));
                c.translate((getWidth()-size)/2,(getHeight()-size)/2);
                c.scale(size/24,size/24);
                c.drawPath(path,pen);
            }
        };
    }
    View iconButton(Mark mark,String name,Runnable action) {
        View v=icon(mark,WHITE);
        v.setContentDescription(name);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));
        tap(v,action);
        return v;
    }
}
