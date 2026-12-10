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

    /** Airport Chaos (C-XWtj4_6Ck) at day 4, against the 5 long-form uploads it was compared with, from the real check-up. */
    private static VideoStats real(String id, long views, double avp, double avd, long seconds, Long impressions, Double ctr) {
        return new VideoStats(id, id, views, views * avd / 60, avp, avd, 0, 1, 0, 0, impressions, ctr, seconds);
    }

    private static List<VideoStats> realPeers() {
        return List.of(real("_fYvMwtbzwo", 572, 13.1, 107, 816, null, null), real("028mEdXsNio", 160, 16.8, 124, 736, null, null),
                real("JOqRQazAahA", 83, 29.8, 87, 291, null, null), real("RbvymqRZ6co", 58, 32.2, 155, 480, null, null),
                real("7cfw09QgLpQ", 11, 39.5, 114, 291, null, null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aLongVideoThatHeldPeopleLongerIsNotARetentionProblem() {
        Map<String, Object> r = calculator.compare(real("C-XWtj4_6Ck", 65, 13.49, 166, 1173, null, null), realPeers(), 4);
        assertThat((Map<String, Object>) r.get("length")).containsEntry("muchLongerThanUsual", true).containsEntry("usualDurationSeconds", 480L);
        assertThat(diagnosis(r)).extracting(d -> d.get("area") + ":" + d.get("priority")).containsExactly("PACKAGING:MEDIUM", "LENGTH:LOW");
        assertThat((String) diagnosis(r).get(0).get("finding")).contains("65 against 83").contains("fewer people clicked");
        assertThat((String) diagnosis(r).get(1).get("finding")).contains("20 minutes long against your usual 8 minutes").contains("2:46");
        List<Map<String, Object>> areas = (List<Map<String, Object>>) r.get("areas");
        assertThat(areas).filteredOn(a -> "RETENTION".equals(a.get("area"))).first()
                .satisfies(a -> assertThat(a).containsEntry("metric", "averageViewDuration").containsEntry("verdict", "STRONG"));
    }

    @Test
    void studioClickThroughRateBelowTwoPercentIsThePackagingProblem() {
        // 1,670 impressions at 1.26% typed in from YouTube Studio; no click-through history for the other videos.
        Map<String, Object> r = calculator.compare(real("C-XWtj4_6Ck", 65, 13.49, 166, 1173, 1670L, 0.0126), realPeers(), 4);
        Map<String, Object> first = diagnosis(r).get(0);
        assertThat(first).containsEntry("area", "PACKAGING").containsEntry("priority", "HIGH");
        assertThat((String) first.get("finding")).contains("1.26% of 1,670 impressions").contains("between 2% and 10%");
    }

    @Test
    void aLongerVideoWatchedForFewerMinutesIsStillARetentionProblem() {
        Map<String, Object> r = calculator.compare(real("t", 65, 6.0, 70, 1173, null, null), realPeers(), 4);
        assertThat(diagnosis(r)).filteredOn(d -> "RETENTION".equals(d.get("area"))).singleElement()
                .satisfies(d -> assertThat((String) d.get("finding")).contains("1:10 on average against your usual 1:54"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void noRankWhenEveryVideoHasTheSameValue() {
        Map<String, Object> r = calculator.compare(real("C-XWtj4_6Ck", 65, 13.49, 166, 1173, null, null), realPeers(), 4);
        Map<String, Object> subs = ((List<Map<String, Object>>) r.get("metrics")).stream()
                .filter(m -> "subscribersPer1000Views".equals(m.get("key"))).findFirst().orElseThrow();
        assertThat(subs).doesNotContainKeys("rank", "rankOf").containsEntry("verdict", null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void typicalStudioClickThroughRateIsTypicalWithoutHistory() {
        Map<String, Object> r = calculator.compare(real("t", 83, 29, 114, 480, 2000L, 0.045), realPeers(), 4);
        Map<String, Object> ctr = ((List<Map<String, Object>>) r.get("metrics")).stream()
                .filter(m -> "clickThroughRate".equals(m.get("key"))).findFirst().orElseThrow();
        assertThat(ctr).containsEntry("verdict", "TYPICAL").containsEntry("benchmark", "YOUTUBE_TYPICAL_RANGE");
    }
}
