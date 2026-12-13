package com.curio.tv;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * 叠在最上层的虚拟光标。本身不接收触摸、不抢焦点，
 * 只负责把遥控器挪出来的那个点画成一个箭头。
 *
 * 尺寸按屏幕密度换算：电视 1080p 上 density 通常是 2.0。
 * 1.2 之前是 26dp（约 52px），压在网页上太挡视线；1.3 收到 13dp（约 26px），
 * 同时把描边收细，靠高对比而不是靠体积来保证三米外看得见。
 */
public class PointerView extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final Path arrowHalo = new Path();

    private float x = 0f, y = 0f;
    private boolean visible = false;
    /** 箭头长度（像素），按 density 算好，最小 22。 */
    private float size = 22f;

    public PointerView(Context c, AttributeSet a) {
        super(c, a);
        float d = c.getResources().getDisplayMetrics().density;
        if (d <= 0f) d = 1f;
        size = Math.max(22f, 13f * d);

        halo.setColor(haloColor(c));
        halo.setStyle(Paint.Style.STROKE);
        halo.setStrokeWidth(Math.max(3f, size * 0.22f));
        halo.setStrokeJoin(Paint.Join.ROUND);

        fill.setColor(c.getResources().getColor(R.color.accent));
        fill.setStyle(Paint.Style.FILL);

        stroke.setColor(c.getResources().getColor(R.color.accent_ink));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(2f, size * 0.11f));
        stroke.setStrokeJoin(Paint.Join.ROUND);

        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
    }

    /** 底衬色跟主题反着来：深色界面用黑衬，浅色界面用白衬，箭头在任何网页上都跳出来。 */
    private static int haloColor(Context c) {
        boolean dark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return dark ? 0xCC000000 : 0xCCFFFFFF;
    }

    /** 关掉触摸，让下面的 WebView 和按钮照常收到事件。 */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        return false;
    }

    public void moveTo(float px, float py) {
        x = px;
        y = py;
        if (!visible) visible = true;
        invalidate();
    }

    public void show(boolean s) {
        if (visible != s) {
            visible = s;
            invalidate();
        }
    }

    public boolean shown() {
        return visible;
    }

    public float px() { return x; }
    public float py() { return y; }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!visible) return;
        final float s = size;
        buildPath(arrow, 0f);
        buildPath(arrowHalo, 0f);
        // 先画深色底衬，再填白，最后青色描边 —— 任何底色上都跳出来
        canvas.drawPath(arrowHalo, halo);
        canvas.drawPath(arrow, fill);
        canvas.drawPath(arrow, stroke);
    }

    private void buildPath(Path p, float grow) {
        final float s = size + grow;
        p.reset();
        p.moveTo(x, y);
        p.lineTo(x, y + s);
        p.lineTo(x + s * 0.34f, y + s * 0.72f);
        p.lineTo(x + s * 0.58f, y + s);
        p.lineTo(x + s * 0.76f, y + s * 0.9f);
        p.lineTo(x + s * 0.52f, y + s * 0.62f);
        p.lineTo(x + s, y + s * 0.62f);
        p.close();
    }
}
