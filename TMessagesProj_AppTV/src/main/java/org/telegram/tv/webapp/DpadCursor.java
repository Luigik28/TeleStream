package org.telegram.tv.webapp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * On-screen pointer driven by the remote's D-PAD, for web pages that were made for touch.
 *
 * Arrows move the pointer (faster while held), OK taps where the pointer is (press on key
 * down, release on key up, so long-press works too), and pushing against the top/bottom edge
 * of the bounds scrolls whatever is under the pointer. Taps and scrolls are injected into the
 * window's view tree at the pointer's window coordinates, so they reach the right view through
 * any scaled parent.
 */
final class DpadCursor extends View {

    private final View target; // window decor view events are injected into
    private final Rect bounds = new Rect(); // allowed area, in this view's coordinates
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    private float x = -1, y = -1;
    private long touchDownTime = -1;

    /** Hidden after a few seconds without keys, so it doesn't sit on top of a video. */
    private static final long IDLE_HIDE_MS = 3000;
    private final Runnable hideWhenIdle = () -> animate().alpha(0f).setDuration(300).start();

    DpadCursor(Context context, View target) {
        super(context);
        this.target = target;
        density = context.getResources().getDisplayMetrics().density;
        fill.setColor(0xCCFFFFFF);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * density);
        ring.setColor(0xFF1E88E5);
        setClickable(false);
        setFocusable(false);
    }

    void setBounds(Rect r) {
        bounds.set(r);
        if (x < 0 || y < 0) {
            x = bounds.exactCenterX();
            y = bounds.exactCenterY();
        }
        clamp();
        invalidate();
    }

    /** @return true if the key was consumed. */
    boolean onKey(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (down) {
            animate().cancel();
            setAlpha(1f);
            removeCallbacks(hideWhenIdle);
            postDelayed(hideWhenIdle, IDLE_HIDE_MS);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) move(code, event.getRepeatCount());
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
                if (down && event.getRepeatCount() == 0) {
                    touchDownTime = SystemClock.uptimeMillis();
                    injectTouch(MotionEvent.ACTION_DOWN);
                } else if (!down && touchDownTime >= 0) {
                    injectTouch(MotionEvent.ACTION_UP);
                    touchDownTime = -1;
                }
                return true;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                if (down) scroll(+8f);
                return true;
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (down) scroll(-8f);
                return true;
        }
        return false;
    }

    private void move(int code, int repeat) {
        float step = Math.min(6 + repeat * 3, 36) * density;
        float edge = 4 * density;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (y - step < bounds.top + edge) { y = bounds.top + edge; scroll(+1.5f); } else y -= step;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (y + step > bounds.bottom - edge) { y = bounds.bottom - edge; scroll(-1.5f); } else y += step;
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                x -= step;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                x += step;
                break;
        }
        clamp();
        if (touchDownTime >= 0) injectTouch(MotionEvent.ACTION_MOVE);
        invalidate();
    }

    private void clamp() {
        if (bounds.isEmpty()) return;
        x = Math.max(bounds.left, Math.min(bounds.right - 1, x));
        y = Math.max(bounds.top, Math.min(bounds.bottom - 1, y));
    }

    private float[] windowPoint() {
        int[] loc = new int[2];
        getLocationInWindow(loc);
        return new float[]{loc[0] + x, loc[1] + y};
    }

    private void injectTouch(int action) {
        float[] p = windowPoint();
        MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        props.id = 0;
        props.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = p[0];
        coords.y = p[1];
        coords.pressure = 1f;
        coords.size = 0.05f;
        coords.touchMajor = coords.touchMinor = 8 * density;
        long now = SystemClock.uptimeMillis();
        MotionEvent ev = MotionEvent.obtain(touchDownTime >= 0 ? touchDownTime : now, now, action, 1,
            new MotionEvent.PointerProperties[]{props}, new MotionEvent.PointerCoords[]{coords},
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        target.dispatchTouchEvent(ev);
        ev.recycle();
    }

    /** Positive = scroll content up (towards the top of the page), like a mouse wheel. */
    private void scroll(float amount) {
        float[] p = windowPoint();
        MotionEvent.PointerProperties props = new MotionEvent.PointerProperties();
        props.id = 0;
        props.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = p[0];
        coords.y = p[1];
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, amount);
        long now = SystemClock.uptimeMillis();
        MotionEvent ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
            new MotionEvent.PointerProperties[]{props}, new MotionEvent.PointerCoords[]{coords},
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        target.dispatchGenericMotionEvent(ev);
        ev.recycle();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (x < 0 || y < 0) return;
        float r = (touchDownTime >= 0 ? 7 : 10) * density;
        canvas.drawCircle(x, y, r, fill);
        canvas.drawCircle(x, y, r, ring);
    }
}
