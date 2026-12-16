package com.s3g.midixy;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Gives the second tap to reset before a single tap can write a value or open a chooser. */
final class BoxTouch {
    private final View host;
    private final int dragSlop, tapSlop;
    private MotionEvent down, up;
    private Object scope;
    private long key;
    private boolean tracking, dragging, second;
    private BooleanSupplier current;
    private Runnable reset;
    private Consumer<MotionEvent> normal;
    private final Runnable confirm = this::confirmSingle;

    BoxTouch(View host) {
        this.host = host;
        ViewConfiguration config = ViewConfiguration.get(host.getContext());
        dragSlop = config.getScaledTouchSlop();
        tapSlop = config.getScaledDoubleTapSlop();
        host.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { clear(); }
        });
    }

    static void bind(View host, Runnable reset, View... children) {
        BoxTouch tap = new BoxTouch(host);
        View.OnTouchListener listener = (v, e) -> {
            if (!v.isEnabled()) { tap.clear(); return false; }
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
                tap.begin(e, host, 0, () -> v.isShown() && v.isEnabled(), reset, v::onTouchEvent);
            else return tap.event(e);
            return true;
        };
        host.setOnTouchListener(listener);
        for (View child : children) child.setOnTouchListener(listener);
    }

    void begin(MotionEvent e, Object target, long field, BooleanSupplier valid, Runnable restore,
               Consumer<MotionEvent> touch) {
        boolean pair = up != null && scope == target && key == field && current.getAsBoolean()
                && e.getEventTime() - up.getEventTime() <= ViewConfiguration.getDoubleTapTimeout()
                && distance(e, up) <= tapSlop;
        if (!pair && up != null) confirmSingle();
        clear();
        scope = target;
        key = field;
        current = valid;
        reset = restore;
        normal = touch;
        down = MotionEvent.obtain(e);
        if (host.getParent() != null) host.getParent().requestDisallowInterceptTouchEvent(true);
        tracking = true;
        second = pair;
    }

    boolean event(MotionEvent e) {
        if (!tracking) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL || !current.getAsBoolean()) {
            if (dragging) {
                MotionEvent cancel = MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                normal.accept(cancel);
                cancel.recycle();
            }
            clear();
            return true;
        }
        if (!dragging && (distance(e, down) > dragSlop || action == MotionEvent.ACTION_POINTER_DOWN ||
                e.getEventTime() - down.getEventTime() >= ViewConfiguration.getLongPressTimeout())) {
            dragging = true;
            normal.accept(down);
            if (!tracking) return true;
        }
        if (dragging) {
            normal.accept(e);
            if (action == MotionEvent.ACTION_UP) clear();
        } else if (action == MotionEvent.ACTION_UP) {
            tracking = false;
            if (second) {
                Runnable actionToRun = reset;
                clear();
                actionToRun.run();
            } else {
                up = MotionEvent.obtain(e);
                host.postDelayed(confirm, ViewConfiguration.getDoubleTapTimeout());
            }
        }
        return true;
    }

    private static double distance(MotionEvent a, MotionEvent b) {
        return Math.hypot(a.getRawX() - b.getRawX(), a.getRawY() - b.getRawY());
    }

    private void confirmSingle() {
        if (up == null) return;
        MotionEvent first = down, last = up;
        Consumer<MotionEvent> send = normal;
        boolean valid = current.getAsBoolean();
        down = up = null;
        clear();
        if (valid) { send.accept(first); send.accept(last); }
        first.recycle();
        last.recycle();
    }

    void clear() {
        host.removeCallbacks(confirm);
        if (down != null) down.recycle();
        if (up != null) up.recycle();
        down = up = null;
        tracking = dragging = second = false;
        current = null;
        normal = null;
        reset = null;
        scope = null;
    }
}
