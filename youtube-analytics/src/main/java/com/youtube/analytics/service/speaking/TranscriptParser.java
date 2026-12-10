package com.youtube.analytics.service.speaking;

import com.youtube.analytics.service.speaking.SpeechAnalyzer.Segment;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a pasted transcript into segments. Understands SRT/VTT cues, lines that start with a
 * timestamp such as "[01:23] text" or "1:23 text", and falls back to one untimed segment.
 */
public final class TranscriptParser {

    private static final String TIME = "(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})(?:[.,](\\d{1,3}))?";
    private static final Pattern CUE = Pattern.compile("^\\s*" + TIME + "\\s*-->\\s*" + TIME + ".*$");
    private static final Pattern LINE_STAMP = Pattern.compile("^\\s*\\[?" + TIME + "\\]?\\s*[-–:]?\\s+(.+)$");

    private TranscriptParser() { }

    public static List<Segment> parse(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<Segment> cues = parseCues(text);
        if (!cues.isEmpty()) return cues;
        List<Segment> stamped = parseLineStamps(text);
        if (!stamped.isEmpty()) return stamped;
        return List.of(new Segment(-1, -1, text.trim()));
    }

    private static List<Segment> parseCues(String text) {
        List<Segment> segments = new ArrayList<>();
        String[] lines = text.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            Matcher m = CUE.matcher(lines[i]);
            if (!m.matches()) continue;
            double start = seconds(m.group(1), m.group(2), m.group(3), m.group(4));
            double end = seconds(m.group(5), m.group(6), m.group(7), m.group(8));
            StringBuilder cue = new StringBuilder();
            while (i + 1 < lines.length && !lines[i + 1].isBlank() && !CUE.matcher(lines[i + 1]).matches()) {
                cue.append(cue.isEmpty() ? "" : " ").append(lines[++i].trim());
            }
            String clean = cue.toString().replaceAll("<[^>]+>", "").trim();
            if (!clean.isBlank()) segments.add(new Segment(start, end, clean));
        }
        return segments;
    }

    private static List<Segment> parseLineStamps(String text) {
        List<double[]> starts = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (String line : text.split("\\R")) {
            Matcher m = LINE_STAMP.matcher(line);
            if (m.matches()) {
                starts.add(new double[]{seconds(m.group(1), m.group(2), m.group(3), m.group(4))});
                texts.add(m.group(5).trim());
            } else if (!texts.isEmpty() && !line.isBlank()) {
                texts.set(texts.size() - 1, texts.get(texts.size() - 1) + " " + line.trim());
            }
        }
        // Require several stamped lines so ordinary prose that starts with a time is not misread.
        if (starts.size() < 3) return List.of();
        List<Segment> segments = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            double start = starts.get(i)[0];
            // Each line ends where the next begins; the last gets a reading-speed estimate.
            double end = i + 1 < starts.size() ? starts.get(i + 1)[0] : start + Math.max(2, texts.get(i).split("\\s+").length / 2.5);
            segments.add(new Segment(start, Math.max(start, end), texts.get(i)));
        }
        return segments;
    }

    private static double seconds(String h, String m, String s, String fraction) {
        double value = (h == null ? 0 : Integer.parseInt(h) * 3600) + Integer.parseInt(m) * 60 + Integer.parseInt(s);
        if (fraction != null) value += Integer.parseInt(fraction) / Math.pow(10, fraction.length());
        return value;
    }
}
