package com.s3g.nout;

import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RectShape;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.SeekBar;

import java.util.ArrayList;

/** Keeps the controller highlight on the panel even when the ring display has Android input focus. */
final class NoutPanelNavigation {
    private static final Object SELECT_ON_FOCUS = new Object();
    private final int stroke;
    private final ShapeDrawable outline = new ShapeDrawable(new RectShape());
    private final View.OnLayoutChangeListener resize = (view, l, t, r, b, ol, ot, or, ob) -> positionOutline();
    private final View.OnAttachStateChangeListener detach = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) {
            if (view == current) clear();
        }
    };
    private ViewGroup panel;
    private View current;
    private boolean adjusting;

    NoutPanelNavigation(int stroke) {
        this.stroke = stroke;
        Paint paint = outline.getPaint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setAntiAlias(true);
    }

    static void selectOnFocus(Button button) { button.setTag(SELECT_ON_FOCUS); }

    void clear() {
        if (current != null) {
            panel.getOverlay().remove(outline);
            current.removeOnLayoutChangeListener(resize);
            current.removeOnAttachStateChangeListener(detach);
        }
        panel = null;
        current = null;
        adjusting = false;
    }

    void focus(ViewGroup root, View target) {
        clear();
        if (!available(target) || root == null) return;
        panel = root;
        current = target;
        outline.getPaint().setColor(Color.WHITE);
        positionOutline();
        target.addOnLayoutChangeListener(resize);
        target.addOnAttachStateChangeListener(detach);
        root.getOverlay().add(outline);
    }

    void move(ViewGroup root, View initial, int keyCode) {
        if (root == null) return;
        boolean horizontal = keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean forward = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
        int direction = horizontal ? (forward ? View.FOCUS_RIGHT : View.FOCUS_LEFT)
                : (forward ? View.FOCUS_DOWN : View.FOCUS_UP);
        View from = selected(root, initial, direction);
        if (from == null) return;
        if (adjusting && horizontal) {
            ((SeekBar) from).onKeyDown(keyCode, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            return;
        }
        ArrayList<View> choices = focusables(root, direction);
        Rect origin = bounds(root, from), rect = new Rect();
        View best = from;
        float bestScore = Float.POSITIVE_INFINITY;
        boolean bestInLine = false;
        for (View candidate : choices) {
            if (candidate == from || !available(candidate)) continue;
            candidate.getDrawingRect(rect);
            root.offsetDescendantRectToMyCoords(candidate, rect);
            int dx = rect.centerX() - origin.centerX(), dy = rect.centerY() - origin.centerY();
            int primary = horizontal ? dx : dy, secondary = horizontal ? dy : dx;
            if (forward ? primary <= 0 : primary >= 0) continue;
            boolean inLine = horizontal ? rect.top < origin.bottom && rect.bottom > origin.top
                    : rect.left < origin.right && rect.right > origin.left;
            float score = primary * (float) primary + 4f * secondary * secondary;
            if ((inLine && !bestInLine) || (inLine == bestInLine && score < bestScore)) {
                best = candidate;
                bestScore = score;
                bestInLine = inLine;
            }
        }
        if (best == from) return;
        focus(root, best);
        if (best.getTag() == SELECT_ON_FOCUS && !best.isSelected()) best.callOnClick();
    }

    View selected(ViewGroup root, View initial, int direction) {
        if (root == null) return null;
        if (root == panel && available(current)) return current;
        if (available(initial)) {
            focus(root, initial);
            return initial;
        }
        for (View candidate : focusables(root, direction)) {
            if (available(candidate)) {
                focus(root, candidate);
                return candidate;
            }
        }
        return null;
    }

    void toggleSlider() {
        adjusting = !adjusting;
        outline.getPaint().setColor(adjusting ? 0xffffba75 : Color.WHITE);
        outline.invalidateSelf();
    }

    private void positionOutline() {
        if (panel == null || current == null) return;
        Rect rect = bounds(panel, current);
        rect.inset((stroke + 1) / 2, (stroke + 1) / 2);
        outline.setBounds(rect);
    }

    private static boolean available(View view) {
        return (view instanceof Button || view instanceof SeekBar) && view.isEnabled() && view.isShown()
                && view.getWidth() > 0 && view.getHeight() > 0;
    }

    private static Rect bounds(ViewGroup root, View view) {
        Rect rect = new Rect();
        view.getDrawingRect(rect);
        root.offsetDescendantRectToMyCoords(view, rect);
        return rect;
    }

    private static ArrayList<View> focusables(ViewGroup root, int direction) {
        ArrayList<View> views = new ArrayList<>();
        root.addFocusables(views, direction, View.FOCUSABLES_ALL);
        return views;
    }
}
