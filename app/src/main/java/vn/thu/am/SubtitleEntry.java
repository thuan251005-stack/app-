package vn.thu.am;

/**
 * Một câu phụ đề đã nhận dạng được ở Chặng 1.
 */
public class SubtitleEntry {
    public final int index;
    public final String text;
    public final String timeLabel;
    public final float durationSec;
    public final long processMs;

    public SubtitleEntry(int index, String text, String timeLabel, float durationSec, long processMs) {
        this.index = index;
        this.text = text;
        this.timeLabel = timeLabel;
        this.durationSec = durationSec;
        this.processMs = processMs;
    }
}
