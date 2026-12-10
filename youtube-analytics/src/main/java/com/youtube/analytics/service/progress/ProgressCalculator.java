package com.youtube.analytics.service.progress;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure: compact snapshots from the Speaking Coach, check-up and weekly plan results, and
 * trends across those snapshots ("filler words went from 8.1 to 3.2 per minute").
 */
public class ProgressCalculator {

    /** Which way is better for a measure. A band means "inside this range is best". */
    public enum Better { LOWER, HIGHER, BAND }

    static final int MIN_POINTS = 4;
    static final int RECENT = 3;
    private static final double TOLERANCE = 0.05;

    // ---- snapshots -------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    public Map<String, Object> speakingSnapshot(Map<String, Object> result, String publishedOn, String analyzedOn) {
        Map<String, Object> video = map(result.get("video"));
        Map<String, Object> summary = map(result.get("summary"));
        Map<String, Object> fillers = map(result.get("fillers"));
        Map<String, Object> hook = map(result.get("hook"));
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("videoId", video.get("videoId"));
        s.put("title", video.get("title"));
        s.put("publishedOn", publishedOn);
        s.put("analyzedOn", analyzedOn);
        s.put("transcriptSource", result.get("transcriptSource"));
        s.put("wordsPerMinute", summary.get("wordsPerMinute"));
        s.put("fillersPerMinute", fillers.get("perMinute"));
        s.put("firstWordAtSeconds", hook.get("firstWordAtSeconds"));
        s.put("retentionAt30sPercent", hook.get("retentionAt30sPercent"));
        s.put("narrationCoveragePercent", summary.get("narrationCoveragePercent"));
        Object opening = result.get("opening");
        Double biggest = null;
        if (opening instanceof List<?> steps) {
            for (Object o : steps) {
                Object drop = map(o).get("dropPoints");
                if (drop instanceof Number n && (biggest == null || n.doubleValue() > biggest)) biggest = n.doubleValue();
            }
        }
        s.put("openingBiggestDropPoints", biggest);
        List<Map<String, Object>> recs = (List<Map<String, Object>>) result.getOrDefault("recommendations", List.of());
        recs.stream().filter(r -> "HIGH".equals(r.get("priority"))).findFirst().or(() -> recs.stream().findFirst())
                .ifPresent(r -> { s.put("focusArea", r.get("area")); s.put("focus", r.get("recommendation")); });
        return s;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> checkupSnapshot(Map<String, Object> result) {
        Map<String, Object> video = map(result.get("video"));
        Map<String, Object> byKey = new LinkedHashMap<>();
        for (Object o : (List<Object>) result.getOrDefault("metrics", List.of())) byKey.put(String.valueOf(map(o).get("key")), o);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("videoId", video.get("videoId"));
        s.put("title", video.get("title"));
        s.put("publishedOn", video.get("publishedOn"));
        s.put("format", video.get("format"));
        s.put("ageDays", map(result.get("window")).get("ageDays"));
        s.put("verdict", map(result.get("overall")).get("verdict"));
        for (String key : List.of("views", "clickThroughRate", "averageViewPercentage", "subscribersPer1000Views")) {
            Map<String, Object> m = map(byKey.get(key));
            s.put(key, m.get("value"));
            s.put(key + "Ratio", m.get("ratio"));
        }
        List<Map<String, Object>> diagnosis = (List<Map<String, Object>>) result.getOrDefault("diagnosis", List.of());
        s.put("mainFinding", diagnosis.isEmpty() ? null : diagnosis.get(0).get("area"));
        return s;
    }

    /** True when a new check-up should replace the stored one: the video is now at least as old. */
    public boolean replacesCheckup(Map<String, Object> stored, Map<String, Object> incoming) {
        if (stored == null) return true;
        return number(incoming.get("ageDays")) >= number(stored.get("ageDays"));
    }

    // ---- trends ------------------------------------------------------------------------------

    /**
     * Trend of one measure across snapshots, oldest first. Needs {@value #MIN_POINTS} values;
     * compares the average of the latest {@value #RECENT} with the average of the ones before.
     */
    public Map<String, Object> trend(String key, String label, List<Map<String, Object>> snapshotsOldestFirst,
                                     Better better, double bandLow, double bandHigh) {
        List<Double> values = snapshotsOldestFirst.stream().map(s -> s.get(key))
                .filter(v -> v instanceof Number).map(v -> ((Number) v).doubleValue()).toList();
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("key", key);
        t.put("label", label);
        t.put("points", values.size());
        t.put("first", values.isEmpty() ? null : round(values.get(0)));
        t.put("latest", values.isEmpty() ? null : round(values.get(values.size() - 1)));
        if (values.size() < MIN_POINTS) {
            t.put("direction", null);
            t.put("note", "Needs " + MIN_POINTS + " videos to show a trend; " + values.size() + " so far.");
            return t;
        }
        List<Double> earlier = values.subList(0, values.size() - RECENT), recent = values.subList(values.size() - RECENT, values.size());
        double before = average(earlier), now = average(recent);
        t.put("earlierAverage", round(before));
        t.put("recentAverage", round(now));
        double scoreBefore = score(before, better, bandLow, bandHigh), scoreNow = score(now, better, bandLow, bandHigh);
        double scale = Math.max(Math.abs(before), 1e-9);
        String direction;
        if (better == Better.BAND) {
            direction = Math.abs(scoreNow - scoreBefore) <= TOLERANCE * scale ? "STEADY" : scoreNow > scoreBefore ? "IMPROVING" : "WORSENING";
        } else {
            direction = Math.abs(now - before) <= TOLERANCE * scale ? "STEADY" : scoreNow > scoreBefore ? "IMPROVING" : "WORSENING";
        }
        t.put("direction", direction);
        return t;
    }

    /** Snapshots sorted by a date field (ISO text), oldest first; missing dates go last. */
    public List<Map<String, Object>> oldestFirst(List<Map<String, Object>> snapshots, String dateKey) {
        List<Map<String, Object>> sorted = new ArrayList<>(snapshots);
        sorted.sort(Comparator.comparing(s -> Objects.toString(s.get(dateKey), "9999")));
        return sorted;
    }

    /** Higher score is better. */
    private static double score(double value, Better better, double low, double high) {
        return switch (better) {
            case HIGHER -> value;
            case LOWER -> -value;
            case BAND -> value < low ? -(low - value) : value > high ? -(value - high) : 0;
        };
    }

    // ---- helpers -----------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static double number(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    private static double average(List<Double> v) {
        return v.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    /** Four decimals: click-through rate is stored as a fraction (0.041), so two would show 4% instead of 4.1%. */
    private static double round(double v) {
        return Math.round(v * 10_000) / 10_000.0;
    }
}
