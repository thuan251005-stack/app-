package vn.thu.am;

/**
 * Một câu phụ đề đã nhận dạng được ở Chặng 1 (hỗ trợ so sánh SenseVoice vs Whisper Base).
 */
public class SubtitleEntry {
    public final int index;
    public final String text;
    public final String elapsedLabel; // mốc thời gian từ lúc bấm bắt đầu (00:00)
    public final float durationSec;
    public final long processMs;
    public final String modelTag;     // "SV" hoặc "WH"

    public SubtitleEntry(int index, String text, String elapsedLabel,
                         float durationSec, long processMs, String modelTag) {
        this.index = index;
        this.text = text;
        this.elapsedLabel = elapsedLabel;
        this.durationSec = durationSec;
        this.processMs = processMs;
        this.modelTag = modelTag;
    }
}
