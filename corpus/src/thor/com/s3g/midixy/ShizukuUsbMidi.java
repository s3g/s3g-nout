package com.s3g.midixy;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

final class ShizukuUsbMidi implements RoutUsbMidi {
    private static final int PERMISSION_REQUEST = 141;

    private final Handler handler;
    private final Shizuku.UserServiceArgs service;
    private final Runnable timeout = () -> finish(Result.FAILED);
    private final Shizuku.OnRequestPermissionResultListener permission = this::permissionResult;
    private Consumer<Result> result;
    private BooleanSupplier stillNeeded;
    private ServiceConnection connection;

    static RoutUsbMidi create(Context context, Handler handler) {
        return new ShizukuUsbMidi(context, handler);
    }

    private ShizukuUsbMidi(Context context, Handler handler) {
        this.handler = handler;
        service = new Shizuku.UserServiceArgs(new ComponentName(context, RoutUsbMidiService.class))
                .processNameSuffix("usb_midi").daemon(false);
    }

    @Override public void enable(BooleanSupplier stillNeeded, Consumer<Result> complete) {
        if (result != null) return;
        this.result = complete;
        this.stillNeeded = stillNeeded;
        try {
            if (!Shizuku.pingBinder()) finish(Result.START_SHIZUKU);
            else if (Shizuku.getUid() != 2000) finish(Result.WRONG_BACKEND);
            else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bind();
            else if (Shizuku.shouldShowRequestPermissionRationale()) finish(Result.DENIED);
            else {
                Shizuku.addRequestPermissionResultListener(permission, handler);
                handler.postDelayed(timeout, 60_000);
                Shizuku.requestPermission(PERMISSION_REQUEST);
            }
        } catch (RuntimeException unavailable) {
            Log.w("S3GNOUT", "Shizuku permission request failed", unavailable);
            finish(Result.FAILED);
        }
    }

    private void permissionResult(int request, int grant) {
        if (request != PERMISSION_REQUEST || result == null) return;
        Shizuku.removeRequestPermissionResultListener(permission);
        if (grant == PackageManager.PERMISSION_GRANTED) bind();
        else finish(Result.DENIED);
    }

    private void bind() {
        if (!stillNeeded.getAsBoolean()) {
            finish(Result.CANCELED);
            return;
        }
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName component, IBinder binder) {
                if (connection != this) return;
                if (!stillNeeded.getAsBoolean()) {
                    finish(Result.CANCELED);
                    return;
                }
                IRoutUsbMidi usb = IRoutUsbMidi.Stub.asInterface(binder);
                new Thread(() -> {
                    Result outcome = Result.FAILED;
                    try {
                        if (usb.enableMidi()) outcome = Result.SENT;
                    } catch (RemoteException | RuntimeException failure) {
                        Log.w("S3GNOUT", "Shizuku USB MIDI request failed", failure);
                    }
                    Result reply = outcome;
                    handler.post(() -> {
                        if (connection == this) finish(reply);
                    });
                }, "NOUT USB MIDI").start();
            }

            @Override public void onServiceDisconnected(ComponentName component) {
                if (connection == this) finish(Result.FAILED);
            }
        };
        handler.removeCallbacks(timeout);
        handler.postDelayed(timeout, 10_000);
        try { Shizuku.bindUserService(service, connection); }
        catch (RuntimeException failure) {
            Log.w("S3GNOUT", "Could not start the Shizuku MIDI service", failure);
            finish(Result.FAILED);
        }
    }

    private void finish(Result outcome) {
        Consumer<Result> complete = result;
        close();
        if (complete != null) complete.accept(outcome);
    }

    @Override public void close() {
        result = null;
        stillNeeded = null;
        handler.removeCallbacks(timeout);
        Shizuku.removeRequestPermissionResultListener(permission);
        ServiceConnection bound = connection;
        connection = null;
        if (bound == null) return;
        try { Shizuku.unbindUserService(service, bound, true); }
        catch (RuntimeException failure) {
            Log.w("S3GNOUT", "Shizuku MIDI service already closed", failure);
        }
    }
}
