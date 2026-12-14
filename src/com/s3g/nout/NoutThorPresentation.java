package com.s3g.nout;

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

/** Thor's lower-screen control console. The performance field stays on the upper display. */
final class NoutThorPresentation extends Presentation {
    private final NoutActivity owner;
    private final NoutDeck deck;
    private final View controls;

    NoutThorPresentation(NoutActivity owner, Display display, NoutDeck deck, View controls) {
        super(owner, display);
        this.owner = owner;
        this.deck = deck;
        this.controls = controls;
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

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return owner.handleThorKey(event) || super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return owner.handleThorMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) owner.clearControllerFocus();
        return super.dispatchTouchEvent(event);
    }

    @Override protected void onStop() {
        owner.cancelThorController();
        deck.cancel();
        super.onStop();
    }
}
