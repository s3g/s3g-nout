package com.s3g.nout;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.ResultReceiver;

public final class NoutRecordService extends Service {
    static final int STARTED = 1, FINISHED = 2;
    static final String LOWER_SCREEN = "noutLowerScreen";
    private static final String CHANNEL = "nout_recording";
    private static final int NOTIFICATION = 101;
    private NoutTake ownedTake;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) { stopSelf(id); return START_NOT_STICKY; }
        ResultReceiver reply = intent.getParcelableExtra("reply");
        MediaProjection projection = null;
        try {
            if (ownedTake != null) throw new IllegalStateException("A video take is already open.");
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            Intent grant = intent.getParcelableExtra("grant");
            projection = manager.getMediaProjection(android.app.Activity.RESULT_OK, grant);
            if (projection == null) throw new IllegalStateException("Android did not grant screen capture.");
            IBinder lower = intent.getExtras().getBinder(LOWER_SCREEN);
            if (intent.hasExtra(LOWER_SCREEN) && !(lower instanceof NoutDualScreenVideo.Source)) {
                throw new IllegalStateException("The lower NOUT screen is unavailable.");
            }
            NoutTake.start(NoutCapture.recordingFolder(getFilesDir()), projection,
                    (NoutDualScreenVideo.Source) lower, new Handler(),
                    intent.getIntExtra("width", 1600), intent.getIntExtra("height", 1000),
                    getResources().getDisplayMetrics().densityDpi, new NoutTake.Listener() {
                        @Override public void started() { if (reply != null) reply.send(STARTED, null); }
                        @Override public void finished(String message) {
                            ownedTake = null;
                            report(reply, message);
                            stopSelf();
                        }
                    });
            ownedTake = NoutTake.active;
        } catch (RuntimeException failure) {
            if (projection != null) projection.stop();
            report(reply, failure.getMessage() == null ? "Could not start video recording." : failure.getMessage());
            if (ownedTake == null) stopSelf(id);
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "NOUT recording", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, NoutActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("NOUT recording")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private void report(ResultReceiver reply, String message) {
        if (reply == null) return;
        android.os.Bundle data = new android.os.Bundle();
        data.putString("message", message);
        reply.send(FINISHED, data);
    }

    @Override public void onDestroy() {
        if (ownedTake != null) ownedTake.stop();
        super.onDestroy();
    }
}
