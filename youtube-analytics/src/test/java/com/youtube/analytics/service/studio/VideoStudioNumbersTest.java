package com.youtube.analytics.service.studio;

import com.youtube.analytics.service.studio.VideoStudioNumbers.Reach;
import com.youtube.analytics.service.studio.VideoStudioNumbers.Source;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class VideoStudioNumbersTest {

    private final VideoStudioNumbers layout = new VideoStudioNumbers();

    /** Airport Chaos (C-XWtj4_6Ck), YouTube Studio export to 2026-12-10, as API totals. */
    private static Map<String, Object> airportChaos() {
        Map<String, Object> m = new HashMap<>();
        m.put("views", 82); m.put("engagedViews", 31); m.put("estimatedMinutesWatched", 94.314); m.put("averageViewDuration", 149);
        m.put("averageViewPercentage", 12.26); m.put("subscribersGained", 0); m.put("subscribersLost", 0); m.put("likes", 3);
        m.put("dislikes", 0); m.put("comments", 0); m.put("shares", 0); m.put("redViews", 12); m.put("estimatedRedMinutesWatched", 56.442);
        m.put("unavailable", List.of());
        return m;
    }

    private static Map<String, Object> byKey(List<Map<String, Object>> rows, String key) {
        return rows.stream().filter(r -> key.equals(r.get("key"))).findFirst().orElseThrow();
    }

    @Test
    void listsTheStudioColumnsInStudioOrderAndMatchesTheExport() {
        List<Map<String, Object>> rows = layout.rows(airportChaos(), 140L, new Reach(1670L, 0.0126, Source.TYPED_IN, "typed"));
        assertThat(rows).extracting(r -> r.get("label")).containsExactly("Total views", "Engaged views", "Average view duration",
                "Average percentage viewed (%)", "Stayed to watch (%)", "Unique viewers", "Average views per viewer", "New viewers",
                "Returning viewers", "Regular viewers", "Subscribers gained", "Subscribers lost", "Likes", "Shares", "Comments added",
                "Likes (vs dislikes) (%)", "YouTube Premium views", "YouTube Premium watch time (hours)", "Views", "Watch time (hours)",
                "Subscribers", "Thumbnail impressions", "Thumbnail click-through rate (%)");
        assertThat(byKey(rows, "watchHours")).containsEntry("value", 1.5719);
        assertThat(byKey(rows, "premiumWatchHours")).containsEntry("value", 0.9407);
        assertThat(byKey(rows, "likesVsDislikes")).containsEntry("value", 100.0).containsEntry("source", Source.CALCULATED);
        assertThat(byKey(rows, "subscribers")).containsEntry("value", 0.0);
        assertThat(byKey(rows, "clickThroughRate")).containsEntry("value", 1.26).containsEntry("source", Source.TYPED_IN);
        assertThat(byKey(rows, "totalViews")).containsEntry("value", 140.0).containsEntry("source", Source.DATA_API);
    }

    @Test
    void saysWhyStudioOnlyNumbersAreMissing() {
        List<Map<String, Object>> rows = layout.rows(airportChaos(), null, Reach.missing("Only the Reporting API has impressions."));
        for (String key : List.of("stayedToWatch", "uniqueViewers", "averageViewsPerViewer", "newViewers", "returningViewers", "regularViewers")) {
            assertThat(byKey(rows, key)).containsEntry("value", null).containsEntry("source", Source.NOT_IN_API);
        }
        assertThat(byKey(rows, "impressions")).containsEntry("source", Source.NOT_RETURNED).containsEntry("note", "Only the Reporting API has impressions.");
        assertThat(byKey(rows, "totalViews")).containsEntry("source", Source.NOT_RETURNED);
    }

    @Test
    void aRefusedOptionalMetricIsMarkedSoAndTheRestStay() {
        Map<String, Object> totals = airportChaos();
        totals.remove("redViews"); totals.remove("estimatedRedMinutesWatched");
        totals.put("unavailable", List.of("redViews", "estimatedRedMinutesWatched"));
        List<Map<String, Object>> rows = layout.rows(totals, 140L, Reach.missing(""));
        assertThat((String) byKey(rows, "redViews").get("note")).contains("refused");
        assertThat((String) byKey(rows, "premiumWatchHours").get("note")).contains("refused");
        assertThat(byKey(rows, "views")).containsEntry("value", 82.0);
    }

    @Test
    void clickThroughAsPercentOrFraction() {
        assertThat(VideoStudioNumbers.asFraction(1.26)).isEqualTo(0.0126);
        assertThat(VideoStudioNumbers.asFraction(0.0126)).isEqualTo(0.0126);
    }
}
