package com.pigtv.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 设置页行内的开关。
 *
 * 为什么不用 android.widget.Switch：
 *   1. 系统 Switch 的轨道和滑块尺寸是 dp 写死的，这套界面用的是 mm（AutoSize 换算），
 *      两者混在一行里高度对不齐；
 *   2. 系统 Switch 自带 minHeight 48dp 和内部 padding，行高被它顶大，
 *      10 行就塞不进一屏了；
 *   3. 电视上它默认还是 holo 风格的绿色，和强调色 #FFC24A 打架。
 *
 * 这里只画两样东西：圆角轨道 + 圆形滑块。尺寸完全由布局给，颜色在构造时按主题传进来。
 * 自己不接焦点（焦点在整行上），OK 由行去改值，所以 isFocusable 恒为 false。
 */
public class V8Switch extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean checked;
    /** 0 = 关到底，1 = 开到底；动画只动这个值 */
    private float progress;
    private ValueAnimator animator;
    private int trackOn = Color.parseColor("#FFC24A");
    private int trackOff = Color.parseColor("#33FFFFFF");
    private int thumbColor = Color.WHITE;
    /** 行获焦时整行变白底：轨道要压深、滑块要转黑，否则白底上白滑块等于没有开关 */
    private boolean rowFocused;

    public V8Switch(Context context) {
        super(context);
        init();
    }

    public V8Switch(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public V8Switch(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setFocusable(false);
        setClickable(false);
        setWillNotDraw(false);
    }

    /** 主题色由调用方给：深色主题 金/半透明白/白，浅色主题 深金/浅灰/白 */
    public void setColors(int on, int off, int thumb) {
        this.trackOn = on;
        this.trackOff = off;
        this.thumbColor = thumb;
        invalidate();
    }

    /** 由所在行在 onFocusChange 里转达；开关自己永远不接焦点 */
    public void setRowFocused(boolean focused) {
        if (rowFocused == focused) return;
        rowFocused = focused;
        invalidate();
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean value) {
        setChecked(value, false);
    }

    public void setChecked(boolean value, boolean animate) {
        checked = value;
        float target = value ? 1f : 0f;
        if (animator != null) {
            animator.cancel();
        }
        if (!animate) {
            progress = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(progress, target);
        animator.setDuration(160);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = h / 2f;

        // 白底行上，半透明白轨道和白滑块都糊成一片，换成淡黑轨道 + 深色滑块
        int off = rowFocused ? 0x1F000000 : trackOff;
        int thumb = (rowFocused && !checked) ? 0xFF141006 : thumbColor;

        // 轨道：开一半时按 progress 在关色和开色之间插值，滑块走的同时颜色也走
        int track = blend(off, trackOn, progress);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(track);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, r, r, paint);

        // 滑块：直径留出 4mm 的内缩，左右各留同样的边
        float inset = h * 0.14f;
        float d = h - inset * 2;
        float left = inset + progress * (w - d - inset * 2);
        paint.setColor(thumb);
        canvas.drawCircle(left + d / 2f, h / 2f, d / 2f, paint);
    }

    private static int blend(int from, int to, float t) {
        float f = Math.max(0f, Math.min(1f, t));
        int a = (int) (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f);
        int r = (int) (Color.red(from) + (Color.red(to) - Color.red(from)) * f);
        int g = (int) (Color.green(from) + (Color.green(to) - Color.green(from)) * f);
        int b = (int) (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f);
        return Color.argb(a, r, g, b);
    }
}
