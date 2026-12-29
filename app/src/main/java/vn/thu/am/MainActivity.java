package vn.thu.am;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.*;
import android.widget.*;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private final Runnable refresh = new Runnable() {
        public void run() {
            status.setText(CaptureService.status);
            handler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 120, 48, 48);
        Button start = new Button(this);
        start.setText("Bắt đầu thu");
        start.setOnClickListener(v -> requestPermissions(new String[]{
                Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 1));
        Button stop = new Button(this);
        stop.setText("Dừng");
        stop.setOnClickListener(v -> stopService(new Intent(this, CaptureService.class)));
        status = new TextView(this);
        status.setTextSize(22);
        box.addView(start);
        box.addView(stop);
        box.addView(status);
        setContentView(box);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != 0) {
            CaptureService.status = "Bạn cần cho phép quyền ghi âm.";
            return;
        }
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        startActivityForResult(m.createScreenCaptureIntent(), 2);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == 2 && result == RESULT_OK) {
            startForegroundService(new Intent(this, CaptureService.class)
                    .putExtra("code", result).putExtra("data", data));
        }
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(refresh); }
}
