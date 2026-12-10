package com.youtube.analytics.service.progress;

import com.youtube.analytics.service.progress.ProgressCalculator.Better;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.DoubleStream;

import static org.assertj.core.api.Assertions.assertThat;

class ProgressCalculatorTest {

    private final ProgressCalculator calc = new ProgressCalculator();

    private static List<Map<String, Object>> series(String key, double... values) {
        return DoubleStream.of(values).mapToObj(v -> Map.<String, Object>of(key, v)).toList();
    }

    @Test
    void fillerWordsGoingDownIsImproving() {
        Map<String, Object> t = calc.trend("f", "Fillers", series("f", 8.1, 7.5, 6.0, 4.0, 3.5, 3.2), Better.LOWER, 0, 0);
        assertThat(t).containsEntry("first", 8.1).containsEntry("latest", 3.2).containsEntry("earlierAverage", 7.2)
                .containsEntry("recentAverage", 3.5667).containsEntry("direction", "IMPROVING");
    }

    @Test
    void retentionGoingDownIsWorseningAndSmallChangesAreSteady() {
        assertThat(calc.trend("r", "R", series("r", 60, 58, 52, 50, 49), Better.HIGHER, 0, 0)).containsEntry("direction", "WORSENING");
        assertThat(calc.trend("r", "R", series("r", 50, 51, 50, 50.5, 49.8), Better.HIGHER, 0, 0)).containsEntry("direction", "STEADY");
    }

    @Test
    void speakingPaceImprovesWhenItMovesIntoTheComfortableBand() {
        // 230 wpm (too fast) down to ~150: inside 130–160.
        assertThat(calc.trend("w", "W", series("w", 232, 225, 150, 148, 155), Better.BAND, 130, 160)).containsEntry("direction", "IMPROVING");
        // Moving around inside the band is steady.
        assertThat(calc.trend("w", "W", series("w", 135, 150, 140, 158, 145), Better.BAND, 130, 160)).containsEntry("direction", "STEADY");
    }

    @Test
    void keepsPrecisionForClickThroughFractions() {
        Map<String, Object> t = calc.trend("c", "CTR", series("c", 0.041, 0.043, 0.039, 0.048, 0.052), Better.HIGHER, 0, 0);
        assertThat(t).containsEntry("first", 0.041).containsEntry("latest", 0.052).containsEntry("earlierAverage", 0.042);
    }

    @Test
    void needsFourValuesAndSkipsMissingOnes() {
        List<Map<String, Object>> s = List.of(Map.of("r", 50.0), Map.of(), Map.of("r", 55.0), Map.of("r", 60.0));
        Map<String, Object> t = calc.trend("r", "R", s, Better.HIGHER, 0, 0);
        assertThat(t).containsEntry("points", 3).containsEntry("direction", null);
        assertThat((String) t.get("note")).contains("Needs 4 videos").contains("3 so far");
    }

    @Test
    void speakingSnapshotKeepsTheMeasuresThatMatter() {
        Map<String, Object> result = Map.of(
                "video", Map.of("videoId", "C-XWtj4_6Ck", "title", "Airport Chaos"),
                "transcriptSource", "YOUTUBE_CAPTIONS",
                "summary", Map.of("wordsPerMinute", 232.0, "narrationCoveragePercent", 70.0),
                "fillers", Map.of("perMinute", 8.1),
                "hook", Map.of("firstWordAtSeconds", 6.0, "retentionAt30sPercent", 29.2),
                "opening", List.of(Map.of("dropPoints", 0.0), Map.of("dropPoints", 48.8), Map.of("dropPoints", 1.8)),
                "recommendations", List.of(Map.of("area", "PACE", "priority", "MEDIUM", "recommendation", "Slow down."),
                        Map.of("area", "FILLERS", "priority", "HIGH", "recommendation", "Fewer fillers.")));
        Map<String, Object> s = calc.speakingSnapshot(result, "2026-12-01", "2026-12-10");
        assertThat(s).containsEntry("videoId", "C-XWtj4_6Ck").containsEntry("publishedOn", "2026-12-01")
                .containsEntry("fillersPerMinute", 8.1).containsEntry("retentionAt30sPercent", 29.2)
                .containsEntry("openingBiggestDropPoints", 48.8).containsEntry("focusArea", "FILLERS");
    }

    @Test
    void aCheckupOnlyReplacesOneFromAnEarlierAge() {
        Map<String, Object> day7 = Map.of("ageDays", 7), day28 = Map.of("ageDays", 28);
        assertThat(calc.replacesCheckup(null, day7)).isTrue();
        assertThat(calc.replacesCheckup(day7, day28)).isTrue();
        assertThat(calc.replacesCheckup(day28, day7)).isFalse();
    }

    @Test
    void checkupSnapshotReadsMetricsByKey() {
        Map<String, Object> result = Map.of("status", "READY",
                "video", Map.of("videoId", "v1", "title", "T", "publishedOn", "2026-12-01", "format", "LONG_FORM"),
                "window", Map.of("ageDays", 7), "overall", Map.of("verdict", "WEAK"),
                "metrics", List.of(Map.of("key", "views", "value", 640.0, "ratio", 0.64),
                        Map.of("key", "clickThroughRate", "value", 0.031, "ratio", 0.64)),
                "diagnosis", List.of(Map.of("area", "PACKAGING")));
        Map<String, Object> s = calc.checkupSnapshot(result);
        assertThat(s).containsEntry("views", 640.0).containsEntry("viewsRatio", 0.64).containsEntry("clickThroughRate", 0.031)
                .containsEntry("averageViewPercentage", null).containsEntry("mainFinding", "PACKAGING").containsEntry("ageDays", 7);
    }
}
