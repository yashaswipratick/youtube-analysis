package com.youtube.analytics.service.checkup;

import com.youtube.analytics.service.checkup.UploadCheckupCalculator.VideoStats;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class UploadCheckupCalculatorTest {

    private final UploadCheckupCalculator calculator = new UploadCheckupCalculator();

    private static VideoStats video(String id, long views, double avp, long subs, Long impressions, Double ctr) {
        return new VideoStats(id, "Video " + id, views, views * 3.0, avp, 240, subs, views / 20, views / 100, views / 200, impressions, ctr);
    }

    /** Five typical uploads: ~1,000 views, 40% viewed, 5 subs, 20K impressions at 5% CTR. */
    private static List<VideoStats> peers() {
        return List.of(
                video("p1", 900, 38, 4, 18_000L, 0.050),
                video("p2", 1_000, 40, 5, 20_000L, 0.050),
                video("p3", 1_100, 42, 6, 22_000L, 0.052),
                video("p4", 950, 39, 5, 19_000L, 0.048),
                video("p5", 1_050, 41, 5, 21_000L, 0.051));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> diagnosis(Map<String, Object> r) {
        return (List<Map<String, Object>>) r.get("diagnosis");
    }

    @Test
    @SuppressWarnings("unchecked")
    void comparesWithMedianAndRanks() {
        Map<String, Object> r = calculator.compare(video("t", 2_000, 40, 10, 40_000L, 0.05), peers(), 7);
        Map<String, Object> views = ((List<Map<String, Object>>) r.get("metrics")).get(0);
        assertThat(views).containsEntry("key", "views").containsEntry("value", 2000.0).containsEntry("yourMedian", 1000.0)
                .containsEntry("ratio", 2.0).containsEntry("rank", 1L).containsEntry("rankOf", 6).containsEntry("verdict", "STRONG");
        assertThat((Map<String, Object>) r.get("overall")).containsEntry("headline", "Ahead of your typical upload at this age.");
    }

    @Test
    void flagsPackagingWhenClickRateIsLow() {
        // Same impressions as usual, but only 3% click: a title/thumbnail problem.
        Map<String, Object> r = calculator.compare(video("t", 600, 40, 3, 20_000L, 0.030), peers(), 7);
        Map<String, Object> first = diagnosis(r).get(0);
        assertThat(first).containsEntry("area", "PACKAGING").containsEntry("priority", "HIGH");
        assertThat((String) first.get("finding")).contains("3.0%").contains("5.0%");
        // Click-through arrives as a fraction; keep enough precision to show 3.1%, not 3.0%.
        Map<String, Object> slightlyHigher = diagnosis(calculator.compare(video("t", 600, 40, 3, 20_000L, 0.031), peers(), 7)).get(0);
        assertThat((String) slightlyHigher.get("finding")).contains("3.1%");
        assertThat(diagnosis(r)).noneMatch(d -> "RETENTION".equals(d.get("area")));
    }

    @Test
    void flagsRetentionAndPointsToSpeakingCoach() {
        Map<String, Object> r = calculator.compare(video("t", 1_000, 25, 5, 20_000L, 0.05), peers(), 7);
        assertThat(diagnosis(r)).anySatisfy(d -> {
            assertThat(d).containsEntry("area", "RETENTION");
            assertThat((String) d.get("action")).contains("Speaking Coach");
        });
    }

    @Test
    void suggestsPromotionWhenOnlyReachIsLow() {
        Map<String, Object> r = calculator.compare(video("t", 500, 41, 3, 9_000L, 0.051), peers(), 7);
        assertThat(diagnosis(r)).anySatisfy(d -> {
            assertThat(d).containsEntry("area", "REACH").containsEntry("priority", "MEDIUM");
            assertThat((String) d.get("action")).contains("end screens");
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void skipsPackagingAndReachWhenReachReportIsNotReady() {
        List<VideoStats> noReach = peers().stream().map(p -> new VideoStats(p.videoId(), p.title(), p.views(), p.watchMinutes(),
                p.averageViewPercentage(), p.averageViewDurationSeconds(), p.subscribersGained(), p.likes(), p.comments(), p.shares(), null, null)).toList();
        Map<String, Object> r = calculator.compare(video("t", 1_000, 40, 5, null, null), noReach, 7);
        List<Map<String, Object>> areas = (List<Map<String, Object>>) r.get("areas");
        assertThat(areas).filteredOn(a -> "PACKAGING".equals(a.get("area"))).first().satisfies(a -> assertThat(a.get("verdict")).isNull());
        assertThat(diagnosis(r)).extracting(d -> d.get("area")).containsExactly("TYPICAL");
    }

    @Test
    void needsAtLeastThreeEarlierUploads() {
        Map<String, Object> r = calculator.compare(video("t", 1_000, 40, 5, null, null), peers().subList(0, 2), 3);
        assertThat(r).containsEntry("comparable", false).containsEntry("overall", null);
        assertThat(diagnosis(r)).extracting(d -> d.get("area")).containsExactly("NOT_ENOUGH_HISTORY");
    }
}
