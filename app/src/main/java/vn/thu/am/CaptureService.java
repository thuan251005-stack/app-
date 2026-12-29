package vn.thu.am;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.projection.*;
import android.os.*;

public class CaptureService extends Service {
    static volatile String status = "Chưa thu.";
    private volatile boolean running;
    private MediaProjection projection;

    @Override public IBinder onBind(Intent i) { return null; }

    private Notification note(String text) {
        return new Notification.Builder(this, "thu")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Thử thu âm").setContentText(text).setOnlyAlertOnce(true).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (running) return START_NOT_STICKY;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("thu", "Thu âm", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, note("Đang chờ tiếng…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        try {
            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(intent.getIntExtra("code", 0), intent.getParcelableExtra("data"));
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { stopSelf(); }
            }, new Handler(Looper.getMainLooper()));
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
            AudioRecord record = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .build();
            running = true;
            record.startRecording();
            new Thread(() -> {
                short[] buffer = new short[16000]; // 1 giây
                int total = 0, heard = 0;
                while (running) {
                    int n = record.read(buffer, 0, buffer.length);
                    if (n <= 0) break;
                    int peak = 0;
                    for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs(buffer[i]));
                    total++;
                    if (peak > 500) heard++;
                    status = "Đang thu.\nMức tiếng hiện tại: " + peak
                            + "\nSố giây có tiếng: " + heard + "/" + total;
                    if (running) nm.notify(1, note("Mức " + peak + " · có tiếng " + heard + "/" + total + " giây"));
                }
                record.release();
            }).start();
        } catch (Exception e) {
            status = "Lỗi: " + e.getMessage();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        if (projection != null) projection.stop();
        status = status.replace("Đang thu.", "Đã dừng.");
        super.onDestroy();
    }
}
