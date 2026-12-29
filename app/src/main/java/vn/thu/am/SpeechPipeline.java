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
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.SpeechSegment;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Pipeline Chặng 1 (bản tinh chỉnh & so sánh):
 * Silero VAD (chế độ Phim nhanh hoặc Bình thường, cắt tối đa 8s / 12s)
 * -> hàng đợi giới hạn (tránh trễ dồn)
 * -> SenseVoice int8 hoặc Whisper Base int8 (sherpa-onnx) trên luồng riêng.
 */
public class SpeechPipeline {
    public static final int SAMPLE_RATE = 16000;
    public static final int VAD_WINDOW_SIZE = 512; // 32 ms ở 16 kHz (Silero VAD v5)
    private static final int MAX_QUEUE_SIZE = 8;

    private static final String VAD_ASSET = "silero_vad.onnx";
    private static final String SV_MODEL_ASSET = "sense-voice/model.int8.onnx";
    private static final String SV_TOKENS_ASSET = "sense-voice/tokens.txt";
    private static final String WH_ENCODER_ASSET = "whisper-base/base-encoder.int8.onnx";
    private static final String WH_DECODER_ASSET = "whisper-base/base-decoder.int8.onnx";
    private static final String WH_TOKENS_ASSET = "whisper-base/base-tokens.txt";

    // Lọc thẻ đặc biệt nếu model còn sót (vd: <|zh|>, <|NEUTRAL|>, <|Speech|>)
    private static final Pattern META_TAG_PATTERN = Pattern.compile("<\\|[^|]+\\|>");

    public enum Engine {
        SENSE_VOICE("SV", "SenseVoice int8"),
        WHISPER_BASE("WH", "Whisper Base int8");

        public final String tag;
        public final String label;

        Engine(String tag, String label) {
            this.tag = tag;
            this.label = label;
        }
    }

    public enum VadPreset {
        FAST_MOVIE("Phim / nói nhanh", 0.42f, 0.30f, 0.20f, 8.0f),
        NORMAL("Bình thường", 0.50f, 0.45f, 0.25f, 12.0f);

        public final String label;
        public final float threshold;
        public final float minSilenceSec;
        public final float minSpeechSec;
        public final float maxSpeechSec;

        VadPreset(String label, float threshold, float minSilenceSec, float minSpeechSec, float maxSpeechSec) {
            this.label = label;
            this.threshold = threshold;
            this.minSilenceSec = minSilenceSec;
            this.minSpeechSec = minSpeechSec;
            this.maxSpeechSec = maxSpeechSec;
        }
    }

    public interface Listener {
        void onStateChanged(String message, boolean isError);
        void onSubtitle(SubtitleEntry entry);
        void onStatsChanged(int queueSize, int droppedCount, long lastProcessMs, long avgProcessMs);
    }

    private static final class SpeechTask {
        final float[] samples;
        final String elapsedLabel;

        SpeechTask(float[] samples, String elapsedLabel) {
            this.samples = samples;
            this.elapsedLabel = elapsedLabel;
        }
    }

    private final AssetManager assets;
    private final Engine engine;
    private final VadPreset vadPreset;
    private final Listener listener;
    private final ArrayBlockingQueue<SpeechTask> queue = new ArrayBlockingQueue<>(MAX_QUEUE_SIZE);
    private final AtomicInteger droppedCount = new AtomicInteger(0);

    private Vad vad;
    private OfflineRecognizer recognizer;
    private Thread workerThread;
    private volatile boolean running = false;
    private volatile boolean initialized = false;
    private volatile long sessionStartElapsedMs = 0L;

    private int sentenceCount = 0;
    private long totalProcessMs = 0;
    private long lastProcessMs = 0;

    public SpeechPipeline(AssetManager assets, Engine engine, VadPreset vadPreset, Listener listener) {
        this.assets = assets;
        this.engine = engine != null ? engine : Engine.SENSE_VOICE;
        this.vadPreset = vadPreset != null ? vadPreset : VadPreset.FAST_MOVIE;
        this.listener = listener;
    }

    public void setSessionStartElapsedMs(long elapsedMs) {
        this.sessionStartElapsedMs = elapsedMs;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public void init() throws Exception {
        if (initialized) return;

        listener.onStateChanged("Đang kiểm tra mô hình " + engine.label + "…", false);
        requireAsset(VAD_ASSET, "Thiếu file silero_vad.onnx trong app. Hãy kiểm tra bước tải mô hình trên GitHub Actions.");
        if (engine == Engine.SENSE_VOICE) {
            requireAsset(SV_MODEL_ASSET, "Thiếu file sense-voice/model.int8.onnx trong app.");
            requireAsset(SV_TOKENS_ASSET, "Thiếu file sense-voice/tokens.txt trong app.");
        } else {
            requireAsset(WH_ENCODER_ASSET, "Thiếu file whisper-base/base-encoder.int8.onnx trong app.");
            requireAsset(WH_DECODER_ASSET, "Thiếu file whisper-base/base-decoder.int8.onnx trong app.");
            requireAsset(WH_TOKENS_ASSET, "Thiếu file whisper-base/base-tokens.txt trong app.");
        }

        listener.onStateChanged("Đang nạp Silero VAD (" + vadPreset.label + ")…", false);
        SileroVadModelConfig silero = new SileroVadModelConfig();
        silero.setModel(VAD_ASSET);
        silero.setThreshold(vadPreset.threshold);
        silero.setMinSilenceDuration(vadPreset.minSilenceSec);
        silero.setMinSpeechDuration(vadPreset.minSpeechSec);
        silero.setWindowSize(VAD_WINDOW_SIZE);
        silero.setMaxSpeechDuration(vadPreset.maxSpeechSec);

        VadModelConfig vadConfig = new VadModelConfig();
        vadConfig.setSileroVadModelConfig(silero);
        vadConfig.setSampleRate(SAMPLE_RATE);
        vadConfig.setNumThreads(1);
        vadConfig.setProvider("cpu");
        vadConfig.setDebug(false);
        vad = new Vad(assets, vadConfig);

        listener.onStateChanged("Đang nạp " + engine.label + " (có thể mất vài giây)…", false);
        OfflineModelConfig modelConfig = new OfflineModelConfig();
        if (engine == Engine.SENSE_VOICE) {
            OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig();
            sv.setModel(SV_MODEL_ASSET);
            sv.setLanguage("zh");
            sv.setUseInverseTextNormalization(true);
            modelConfig.setSenseVoice(sv);
            modelConfig.setTokens(SV_TOKENS_ASSET);
        } else {
            OfflineWhisperModelConfig wh = new OfflineWhisperModelConfig();
            wh.setEncoder(WH_ENCODER_ASSET);
            wh.setDecoder(WH_DECODER_ASSET);
            wh.setLanguage("zh");
            wh.setTask("transcribe");
            wh.setTailPaddings(1000);
            modelConfig.setWhisper(wh);
            modelConfig.setTokens(WH_TOKENS_ASSET);
        }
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
        workerThread = new Thread(this::runWorker, "AsrWorker-" + engine.tag);
        workerThread.setPriority(Thread.NORM_PRIORITY);
        workerThread.start();
    }

    private void requireAsset(String path, String vietnameseError) {
        try {
            assets.open(path).close();
        } catch (Exception e) {
            throw new IllegalStateException(vietnameseError);
        }
    }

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
            if (samples == null || samples.length < SAMPLE_RATE / 5) continue; // bỏ đoạn < 0.2s

            long relMs = sessionStartElapsedMs > 0
                    ? Math.max(0L, SystemClock.elapsedRealtime() - sessionStartElapsedMs)
                    : 0L;
            enqueue(samples, formatElapsed(relMs));
        }
    }

    private void enqueue(float[] samples, String elapsedLabel) {
        SpeechTask task = new SpeechTask(samples, elapsedLabel);
        while (!queue.offer(task)) {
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
                task = queue.poll(250, TimeUnit.MILLISECONDS);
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
                            sentenceCount, text, task.elapsedLabel, durationSec, elapsedMs, engine.tag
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

    public static String formatElapsed(long elapsedMs) {
        long totalSec = Math.max(0L, elapsedMs / 1000L);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.getDefault(), "%02d:%02d", m, s);
    }

    public static String safeMessage(Throwable t) {
        if (t == null) return "Lỗi không xác định";
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg;
    }
}
