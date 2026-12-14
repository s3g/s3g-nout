package com.s3g.midixy;

import android.app.Presentation;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** ROUT's control console on the THOR lower display. */
final class RoutThorPresentation extends Presentation {
    private final View controls;
    private final GestureActivity owner;

    RoutThorPresentation(GestureActivity owner, Display display, View controls) {
        super(owner, display);
        this.controls = controls;
        this.owner = owner;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return owner.handleControllerKey(event) || super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return owner.handleControllerMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        owner.controllerTouch(event);
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        FrameLayout stage = new FrameLayout(getContext());
        stage.setBackgroundColor(PanelStyle.BACK);
        ViewParent parent = controls.getParent();
        if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(controls);
        stage.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        setContentView(stage);
    }
}
