package vn.thu.am;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Giao diện Chặng 1 (bản tinh chỉnh & so sánh):
 * - Chọn mô hình: SenseVoice int8 / Whisper Base int8
 * - Chọn chế độ cắt câu VAD: Phim / nói nhanh (max 8s) / Bình thường (max 12s)
 * - Đồng hồ 00:00 tính từ lúc bắt đầu thu để dễ đồng bộ với phim
 * - Danh sách chữ Hán tự cuộn kèm nhãn mô hình (SV/WH) và thời gian xử lý từng câu
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 1;
    private static final int REQ_MEDIA_PROJECTION = 2;

    private static final int COLOR_BG = Color.parseColor("#F5F5F2");
    private static final int COLOR_SURFACE = Color.parseColor("#FFFFFF");
    private static final int COLOR_INK = Color.parseColor("#1C2A2E");
    private static final int COLOR_MUTED = Color.parseColor("#667579");
    private static final int COLOR_LINE = Color.parseColor("#E3E6E2");
    private static final int COLOR_SEAL = Color.parseColor("#B5322B");
    private static final int COLOR_SEAL_SOFT = Color.parseColor("#F9E9E7");
    private static final int COLOR_JADE = Color.parseColor("#1F7A68");
    private static final int COLOR_JADE_SOFT = Color.parseColor("#E6F1EE");
    private static final int COLOR_PILL_OFF = Color.parseColor("#ECEEEA");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<SubtitleEntry> displayList = new ArrayList<>();

    private SpeechPipeline.Engine selectedEngine = SpeechPipeline.Engine.WHISPER_BASE;
    private SpeechPipeline.VadPreset selectedVad = SpeechPipeline.VadPreset.FAST_MOVIE;

    private Button engineSvBtn;
    private Button engineWhBtn;
    private Button vadFastBtn;
    private Button vadNormalBtn;
    private Button startBtn;
    private Button stopBtn;
    private Button clearBtn;
    private TextView statusView;
    private TextView statsView;
    private TextView emptyView;
    private ListView listView;
    private SubtitleAdapter adapter;

    private int lastRenderedVersion = -1;
    private boolean userScrolledUp = false;

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            handler.postDelayed(this, 350);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);

        // Thanh tiêu đề
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(COLOR_SURFACE);
        topBar.setPadding(dp(16), dp(10), dp(16), dp(10));

        TextView badge = new TextView(this);
        badge.setText("汉");
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundRect(COLOR_SEAL, dp(8), 0, 0));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        badgeLp.rightMargin = dp(10);
        topBar.addView(badge, badgeLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Phụ đề tiếng Trung");
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView subtitle = new TextView(this);
        subtitle.setText("Chặng 1 · So sánh SenseVoice & Whisper Base");
        subtitle.setTextColor(COLOR_MUTED);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleCol.addView(title);
        titleCol.addView(subtitle);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(COLOR_LINE);
        root.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Khu vực điều khiển
        LinearLayout controlCard = new LinearLayout(this);
        controlCard.setOrientation(LinearLayout.VERTICAL);
        controlCard.setBackground(roundRect(COLOR_SURFACE, dp(14), dp(1), COLOR_LINE));
        controlCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(dp(12), dp(10), dp(12), dp(6));

        // Hàng chọn mô hình
        LinearLayout engineRow = new LinearLayout(this);
        engineRow.setOrientation(LinearLayout.HORIZONTAL);
        engineRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView engineLbl = makeSmallLabel("Mô hình:");
        engineRow.addView(engineLbl, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));

        engineSvBtn = makeChip("SenseVoice (nhanh)", v -> {
            selectedEngine = SpeechPipeline.Engine.SENSE_VOICE;
            updateSelectorStyles();
        });
        LinearLayout.LayoutParams e1Lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        e1Lp.rightMargin = dp(6);
        engineRow.addView(engineSvBtn, e1Lp);

        engineWhBtn = makeChip("Whisper Base", v -> {
            selectedEngine = SpeechPipeline.Engine.WHISPER_BASE;
            updateSelectorStyles();
        });
        engineRow.addView(engineWhBtn, new LinearLayout.LayoutParams(0, dp(34), 1f));
        controlCard.addView(engineRow);

        // Hàng chọn preset VAD
        LinearLayout vadRow = new LinearLayout(this);
        vadRow.setOrientation(LinearLayout.HORIZONTAL);
        vadRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vrLp.topMargin = dp(6);
        TextView vadLbl = makeSmallLabel("Cắt câu:");
        vadRow.addView(vadLbl, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));

        vadFastBtn = makeChip("Phim nhanh (≤8s)", v -> {
            selectedVad = SpeechPipeline.VadPreset.FAST_MOVIE;
            updateSelectorStyles();
        });
        LinearLayout.LayoutParams v1Lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        v1Lp.rightMargin = dp(6);
        vadRow.addView(vadFastBtn, v1Lp);

        vadNormalBtn = makeChip("Bình thường (≤12s)", v -> {
            selectedVad = SpeechPipeline.VadPreset.NORMAL;
            updateSelectorStyles();
        });
        vadRow.addView(vadNormalBtn, new LinearLayout.LayoutParams(0, dp(34), 1f));
        controlCard.addView(vadRow, vrLp);

        // Hàng nút Bắt đầu / Dừng / Xóa
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);

        startBtn = new Button(this);
        startBtn.setText("Bắt đầu");
        startBtn.setAllCaps(false);
        startBtn.setTextColor(Color.WHITE);
        startBtn.setTypeface(Typeface.DEFAULT_BOLD);
        startBtn.setBackground(roundRect(COLOR_SEAL, dp(10), 0, 0));
        startBtn.setOnClickListener(v -> onStartClicked());
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, dp(42), 1.3f);
        b1Lp.rightMargin = dp(8);
        btnRow.addView(startBtn, b1Lp);

        stopBtn = new Button(this);
        stopBtn.setText("Dừng");
        stopBtn.setAllCaps(false);
        stopBtn.setTextColor(COLOR_INK);
        stopBtn.setTypeface(Typeface.DEFAULT_BOLD);
        stopBtn.setBackground(roundRect(COLOR_PILL_OFF, dp(10), 0, 0));
        stopBtn.setOnClickListener(v -> stopService(new Intent(this, CaptureService.class)));
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        b2Lp.rightMargin = dp(8);
        btnRow.addView(stopBtn, b2Lp);

        clearBtn = new Button(this);
        clearBtn.setText("Xóa");
        clearBtn.setAllCaps(false);
        clearBtn.setTextColor(COLOR_JADE);
        clearBtn.setTypeface(Typeface.DEFAULT_BOLD);
        clearBtn.setBackground(roundRect(COLOR_JADE_SOFT, dp(10), 0, 0));
        clearBtn.setOnClickListener(v -> {
            CaptureService.clearEntries();
            userScrolledUp = false;
            refreshUi();
        });
        btnRow.addView(clearBtn, new LinearLayout.LayoutParams(0, dp(42), 0.7f));
        controlCard.addView(btnRow, brLp);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setTextColor(COLOR_INK);
        statusView.setPadding(dp(10), dp(7), dp(10), dp(7));
        statusView.setBackground(roundRect(Color.parseColor("#EEF1EE"), dp(10), 0, 0));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(8);
        controlCard.addView(statusView, stLp);

        statsView = new TextView(this);
        statsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statsView.setTextColor(COLOR_MUTED);
        LinearLayout.LayoutParams statsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statsLp.topMargin = dp(5);
        controlCard.addView(statsView, statsLp);

        root.addView(controlCard, cardLp);

        // Danh sách câu chữ Hán
        emptyView = new TextView(this);
        emptyView.setText("Chưa có câu nào.\nApp không tự ghi âm khi mở — chọn mô hình rồi bấm \"Bắt đầu\" để đồng bộ với video.");
        emptyView.setTextColor(COLOR_MUTED);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(28), dp(24), dp(28));
        root.addView(emptyView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(8));
        listView.setPadding(dp(12), dp(4), dp(12), dp(16));
        listView.setClipToPadding(false);
        adapter = new SubtitleAdapter();
        listView.setAdapter(adapter);
        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == SCROLL_STATE_TOUCH_SCROLL) {
                    int last = view.getLastVisiblePosition();
                    userScrolledUp = last < adapter.getCount() - 2;
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                if (totalItemCount > 0 && firstVisibleItem + visibleItemCount >= totalItemCount - 1) {
                    userScrolledUp = false;
                }
            }
        });
        root.addView(listView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        updateSelectorStyles();
        refreshUi();
    }

    private TextView makeSmallLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(COLOR_MUTED);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private Button makeChip(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setOnClickListener(listener);
        return b;
    }

    private void updateSelectorStyles() {
        boolean running = CaptureService.isRunning;
        styleChip(engineSvBtn, selectedEngine == SpeechPipeline.Engine.SENSE_VOICE, !running);
        styleChip(engineWhBtn, selectedEngine == SpeechPipeline.Engine.WHISPER_BASE, !running);
        styleChip(vadFastBtn, selectedVad == SpeechPipeline.VadPreset.FAST_MOVIE, !running);
        styleChip(vadNormalBtn, selectedVad == SpeechPipeline.VadPreset.NORMAL, !running);
    }

    private void styleChip(Button b, boolean selected, boolean enabled) {
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.6f);
        if (selected) {
            b.setBackground(roundRect(COLOR_INK, dp(8), 0, 0));
            b.setTextColor(Color.WHITE);
            b.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            b.setBackground(roundRect(COLOR_PILL_OFF, dp(8), 0, 0));
            b.setTextColor(COLOR_INK);
            b.setTypeface(Typeface.DEFAULT);
        }
    }

    private void onStartClicked() {
        List<String> perms = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!perms.isEmpty()) {
            requestPermissions(perms.toArray(new String[0]), REQ_PERMISSIONS);
        } else {
            requestMediaProjection();
        }
    }

    private void requestMediaProjection() {
        try {
            MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
            startActivityForResult(m.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
        } catch (Throwable t) {
            CaptureService.status = "Lỗi mở hộp thoại cấp quyền thu âm: " + SpeechPipeline.safeMessage(t);
            CaptureService.isError = true;
            refreshUi();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (code != REQ_PERMISSIONS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            CaptureService.status = "Bạn cần cho phép quyền ghi âm để thu tiếng phát ra từ Cốc Cốc.";
            CaptureService.isError = true;
            refreshUi();
            return;
        }
        requestMediaProjection();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == REQ_MEDIA_PROJECTION) {
            if (result == RESULT_OK && data != null) {
                try {
                    startForegroundService(new Intent(this, CaptureService.class)
                            .putExtra("code", result)
                            .putExtra("data", data)
                            .putExtra(CaptureService.EXTRA_ENGINE, selectedEngine.name())
                            .putExtra(CaptureService.EXTRA_VAD_PRESET, selectedVad.name()));
                } catch (Throwable t) {
                    CaptureService.status = "Lỗi khởi chạy dịch vụ thu âm: " + SpeechPipeline.safeMessage(t);
                    CaptureService.isError = true;
                }
            } else {
                CaptureService.status = "Bạn đã hủy cấp quyền thu âm màn hình.";
                CaptureService.isError = false;
            }
            refreshUi();
        }
    }

    private void refreshUi() {
        boolean running = CaptureService.isRunning;
        startBtn.setEnabled(!running);
        startBtn.setAlpha(running ? 0.55f : 1f);
        stopBtn.setEnabled(running);
        stopBtn.setAlpha(running ? 1f : 0.55f);
        updateSelectorStyles();

        statusView.setText(CaptureService.status);
        if (CaptureService.isError) {
            statusView.setBackground(roundRect(COLOR_SEAL_SOFT, dp(10), 0, 0));
            statusView.setTextColor(COLOR_SEAL);
        } else if (running) {
            statusView.setBackground(roundRect(COLOR_JADE_SOFT, dp(10), 0, 0));
            statusView.setTextColor(COLOR_JADE);
        } else {
            statusView.setBackground(roundRect(Color.parseColor("#EEF1EE"), dp(10), 0, 0));
            statusView.setTextColor(COLOR_INK);
        }

        String elapsed = (running && CaptureService.sessionStartElapsedMs > 0)
                ? SpeechPipeline.formatElapsed(SystemClock.elapsedRealtime() - CaptureService.sessionStartElapsedMs)
                : "00:00";

        String stats = String.format(Locale.getDefault(),
                "Giờ: %s  ·  Câu: %d  ·  Mức: %d  ·  Chờ: %d  ·  Bỏ: %d  ·  Xử lý: %d ms (TB %d ms)",
                elapsed,
                CaptureService.entries.size(),
                CaptureService.lastPeak,
                CaptureService.queueSize,
                CaptureService.droppedCount,
                CaptureService.lastProcessMs,
                CaptureService.avgProcessMs);
        statsView.setText(stats);

        int ver = CaptureService.dataVersion;
        if (ver != lastRenderedVersion) {
            lastRenderedVersion = ver;
            displayList.clear();
            synchronized (CaptureService.entries) {
                displayList.addAll(CaptureService.entries);
            }
            adapter.notifyDataSetChanged();
            emptyView.setVisibility(displayList.isEmpty() ? View.VISIBLE : View.GONE);
            listView.setVisibility(displayList.isEmpty() ? View.GONE : View.VISIBLE);

            if (!displayList.isEmpty() && !userScrolledUp) {
                listView.post(() -> listView.setSelection(adapter.getCount() - 1));
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refreshTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refreshTask);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private GradientDrawable roundRect(int fill, int radius, int strokeWidth, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor);
        return d;
    }

    private class SubtitleAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return displayList.size();
        }

        @Override
        public SubtitleEntry getItem(int position) {
            return displayList.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder h;
            if (convertView == null) {
                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(roundRect(COLOR_SURFACE, dp(12), dp(1), COLOR_LINE));
                card.setPadding(dp(14), dp(11), dp(14), dp(11));

                TextView meta = new TextView(MainActivity.this);
                meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                meta.setTextColor(COLOR_JADE);
                meta.setTypeface(Typeface.DEFAULT_BOLD);

                TextView hanzi = new TextView(MainActivity.this);
                hanzi.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
                hanzi.setTextColor(COLOR_INK);
                hanzi.setLineSpacing(dp(4), 1f);
                LinearLayout.LayoutParams hanLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hanLp.topMargin = dp(4);

                card.addView(meta);
                card.addView(hanzi, hanLp);

                h = new ViewHolder(meta, hanzi);
                card.setTag(h);
                convertView = card;
            } else {
                h = (ViewHolder) convertView.getTag();
            }

            SubtitleEntry e = getItem(position);
            h.meta.setText(String.format(Locale.getDefault(),
                    "[%s] #%d  ·  %s  ·  dài %.1fs  ·  xử lý %d ms",
                    e.modelTag, e.index, e.elapsedLabel, e.durationSec, e.processMs));
            h.hanzi.setText(e.text);
            return convertView;
        }
    }

    private static class ViewHolder {
        final TextView meta;
        final TextView hanzi;

        ViewHolder(TextView meta, TextView hanzi) {
            this.meta = meta;
            this.hanzi = hanzi;
        }
    }
}
