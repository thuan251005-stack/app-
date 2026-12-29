package vn.thu.am;

import android.content.res.AssetManager;
import android.os.SystemClock;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Pipeline Chặng 1: Silero VAD (cắt câu tối đa 12s) -> hàng đợi giới hạn (tránh trễ dồn)
 * -> SenseVoice int8 (sherpa-onnx) trên luồng riêng.
 */
public class SpeechPipeline {
    public static final int SAMPLE_RATE = 16000;
    public static final int VAD_WINDOW_SIZE = 512; // 32 ms ở 16 kHz (Silero VAD v5)
    private static final float MAX_SPEECH_DURATION_SEC = 12.0f;
    private static final int MAX_QUEUE_SIZE = 8;

    private static final String VAD_ASSET = "silero_vad.onnx";
    private static final String MODEL_ASSET = "sense-voice/model.int8.onnx";
    private static final String TOKENS_ASSET = "sense-voice/tokens.txt";

    // Lọc thẻ đặc biệt nếu SenseVoice còn sót (vd: <|zh|>, <|NEUTRAL|>, <|Speech|>)
    private static final Pattern META_TAG_PATTERN = Pattern.compile("<\\|[^|]+\\|>");

    public interface Listener {
        void onStateChanged(String message, boolean isError);
        void onSubtitle(SubtitleEntry entry);
        void onStatsChanged(int queueSize, int droppedCount, long lastProcessMs, long avgProcessMs);
    }

    private static final class SpeechTask {
        final float[] samples;
        final String timeLabel;

        SpeechTask(float[] samples, String timeLabel) {
            this.samples = samples;
            this.timeLabel = timeLabel;
        }
    }

    private final AssetManager assets;
    private final Listener listener;
    private final ArrayBlockingQueue<SpeechTask> queue = new ArrayBlockingQueue<>(MAX_QUEUE_SIZE);
    private final AtomicInteger droppedCount = new AtomicInteger(0);
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    private Vad vad;
    private OfflineRecognizer recognizer;
    private Thread workerThread;
    private volatile boolean running = false;
    private volatile boolean initialized = false;

    private int sentenceCount = 0;
    private long totalProcessMs = 0;
    private long lastProcessMs = 0;

    public SpeechPipeline(AssetManager assets, Listener listener) {
        this.assets = assets;
        this.listener = listener;
    }

    public boolean isInitialized() {
        return initialized;
    }

    /**
     * Khởi tạo VAD và SenseVoice từ assets (chạy trên luồng nền, không gọi trên UI thread).
     */
    public void init() throws Exception {
        if (initialized) return;

        listener.onStateChanged("Đang kiểm tra mô hình trên máy…", false);
        requireAsset(VAD_ASSET, "Thiếu file silero_vad.onnx trong app. Hãy kiểm tra bước tải mô hình trên GitHub Actions.");
        requireAsset(MODEL_ASSET, "Thiếu file sense-voice/model.int8.onnx trong app. Hãy kiểm tra bước tải mô hình trên GitHub Actions.");
        requireAsset(TOKENS_ASSET, "Thiếu file sense-voice/tokens.txt trong app. Hãy kiểm tra bước tải mô hình trên GitHub Actions.");

        listener.onStateChanged("Đang nạp mô hình Silero VAD…", false);
        SileroVadModelConfig silero = new SileroVadModelConfig();
        silero.setModel(VAD_ASSET);
        silero.setThreshold(0.5f);
        silero.setMinSilenceDuration(0.45f);
        silero.setMinSpeechDuration(0.25f);
        silero.setWindowSize(VAD_WINDOW_SIZE);
        silero.setMaxSpeechDuration(MAX_SPEECH_DURATION_SEC);

        VadModelConfig vadConfig = new VadModelConfig();
        vadConfig.setSileroVadModelConfig(silero);
        vadConfig.setSampleRate(SAMPLE_RATE);
        vadConfig.setNumThreads(1);
        vadConfig.setProvider("cpu");
        vadConfig.setDebug(false);

        vad = new Vad(assets, vadConfig);

        listener.onStateChanged("Đang nạp mô hình nhận dạng SenseVoice (có thể mất vài giây)…", false);
        OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig();
        sv.setModel(MODEL_ASSET);
        sv.setLanguage("zh");
        sv.setUseInverseTextNormalization(true);

        OfflineModelConfig modelConfig = new OfflineModelConfig();
        modelConfig.setSenseVoice(sv);
        modelConfig.setTokens(TOKENS_ASSET);
        modelConfig.setNumThreads(4);
        modelConfig.setProvider("cpu");
        modelConfig.setDebug(false);

        FeatureConfig feat = new FeatureConfig();
        feat.setSampleRate(SAMPLE_RATE);
        feat.setFeatureDim(80);

        OfflineRecognizerConfig recConfig = new OfflineRecognizerConfig();
        recConfig.setFeatConfig(feat);
        recConfig.setModelConfig(modelConfig);
        recConfig.setDecodingMethod("greedy_search");

        recognizer = new OfflineRecognizer(assets, recConfig);

        running = true;
        initialized = true;
        workerThread = new Thread(this::runWorker, "SenseVoiceWorker");
        workerThread.setPriority(Thread.NORM_PRIORITY);
        workerThread.start();
    }

    private void requireAsset(String path, String vietnameseError) throws Exception {
        try {
            assets.open(path).close();
        } catch (Exception e) {
            throw new IllegalStateException(vietnameseError);
        }
    }

    /**
     * Đẩy một khung 512 mẫu PCM16 (16 kHz mono) vào Silero VAD.
     */
    public void feedPcmFrame(short[] pcm, int length) {
        if (!running || vad == null || length <= 0) return;

        float[] floats = new float[length];
        for (int i = 0; i < length; i++) {
            floats[i] = pcm[i] / 32768.0f;
        }

        try {
            vad.acceptWaveform(floats);
            drainVadSegments();
        } catch (Throwable t) {
            listener.onStateChanged("Lỗi cắt câu (VAD): " + safeMessage(t), true);
        }
    }

    /**
     * Xả đoạn tiếng nói còn sót khi người dùng bấm Dừng.
     */
    public void flush() {
        if (!initialized || vad == null) return;
        try {
            vad.flush();
            drainVadSegments();
        } catch (Throwable t) {
            listener.onStateChanged("Lỗi xả bộ đệm VAD: " + safeMessage(t), true);
        }
    }

    private void drainVadSegments() {
        while (vad != null && !vad.empty()) {
            SpeechSegment seg = vad.front();
            vad.pop();
            if (seg == null) continue;
            float[] samples = seg.getSamples();
            if (samples == null || samples.length < SAMPLE_RATE / 4) continue; // bỏ đoạn < 0.25s

            enqueue(samples);
        }
    }

    private void enqueue(float[] samples) {
        String now = timeFmt.format(new Date());
        SpeechTask task = new SpeechTask(samples, now);
        while (!queue.offer(task)) {
            // Hàng đợi đầy -> bỏ câu cũ nhất để không bị trễ dồn
            SpeechTask dropped = queue.poll();
            if (dropped != null) {
                droppedCount.incrementAndGet();
            }
        }
        notifyStats();
    }

    private void runWorker() {
        while (running || !queue.isEmpty()) {
            SpeechTask task;
            try {
                task = queue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            if (task == null) continue;

            OfflineStream stream = null;
            try {
                long t0 = SystemClock.elapsedRealtime();
                stream = recognizer.createStream();
                stream.acceptWaveform(task.samples, SAMPLE_RATE);
                recognizer.decode(stream);
                OfflineRecognizerResult result = recognizer.getResult(stream);
                long elapsedMs = SystemClock.elapsedRealtime() - t0;

                String text = result != null && result.getText() != null ? result.getText() : "";
                text = META_TAG_PATTERN.matcher(text).replaceAll("").trim();

                lastProcessMs = elapsedMs;
                totalProcessMs += elapsedMs;

                if (!text.isEmpty()) {
                    sentenceCount++;
                    float durationSec = task.samples.length / (float) SAMPLE_RATE;
                    listener.onSubtitle(new SubtitleEntry(
                            sentenceCount, text, task.timeLabel, durationSec, elapsedMs
                    ));
                }
                notifyStats();
            } catch (Throwable t) {
                listener.onStateChanged("Lỗi nhận dạng một đoạn: " + safeMessage(t), true);
            } finally {
                if (stream != null) {
                    try {
                        stream.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private void notifyStats() {
        long avg = sentenceCount > 0 ? totalProcessMs / sentenceCount : 0;
        listener.onStatsChanged(queue.size(), droppedCount.get(), lastProcessMs, avg);
    }

    public void release() {
        running = false;
        if (workerThread != null) {
            try {
                workerThread.interrupt();
                workerThread.join(1500);
            } catch (InterruptedException ignored) {
            }
            workerThread = null;
        }
        queue.clear();
        if (vad != null) {
            try {
                vad.release();
            } catch (Throwable ignored) {
            }
            vad = null;
        }
        if (recognizer != null) {
            try {
                recognizer.release();
            } catch (Throwable ignored) {
            }
            recognizer = null;
        }
        initialized = false;
    }

    public static String safeMessage(Throwable t) {
        if (t == null) return "Lỗi không xác định";
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg;
    }
}
