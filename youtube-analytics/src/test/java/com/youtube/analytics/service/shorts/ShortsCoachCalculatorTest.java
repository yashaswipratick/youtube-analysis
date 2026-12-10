package com.youtube.analytics.service.shorts;

import com.youtube.analytics.service.shorts.ShortsCoachCalculator.ShortStats;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ShortsCoachCalculatorTest {

    private static final LocalDate END = LocalDate.of(2026, 12, 8);
    private final ShortsCoachCalculator calculator = new ShortsCoachCalculator();

    private static ShortStats s(String id, int ageDays, long seconds, long views, double avp, long subs) {
        return new ShortStats(id, "Short " + id, END.minusDays(ageDays), seconds, views, avp, seconds * avp / 100, subs, views / 25, views / 200, views / 300);
    }

    /** Six Shorts: "conv" converts best; "viral" gets most views but few subscribers; one tiny Short is unranked. */
    private static List<ShortStats> shorts() {
        return List.of(
                s("viral", 50, 55, 90_000, 62, 18),     // 0.2 subs / 1K
                s("conv", 40, 22, 4_000, 88, 40),       // 10 subs / 1K
                s("a", 30, 25, 3_000, 75, 6),           // 2
                s("b", 20, 28, 2_500, 71, 5),           // 2
                s("c", 10, 50, 2_000, 58, 3),           // 1.5
                s("tiny", 3, 20, 40, 120, 2));          // under 100 views: not ranked
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> r, String key) {
        return (List<Map<String, Object>>) r.get(key);
    }

    @Test
    @SuppressWarnings("unchecked")
    void ranksBySubscribersPerThousandViewsAndIgnoresTinyShorts() {
        Map<String, Object> r = calculator.analyze(shorts(), END);
        assertThat(list(r, "bestConverters")).extracting(m -> m.get("videoId")).startsWith("conv").doesNotContain("tiny");
        assertThat(list(r, "mostViewed").get(0)).containsEntry("videoId", "viral");
        Map<String, Object> summary = (Map<String, Object>) r.get("summary");
        assertThat(summary).containsEntry("shorts", 6).containsEntry("shortsRanked", 5).containsEntry("medianSubscribersPer1000Views", 2.0);
        assertThat(list(r, "shorts")).filteredOn(m -> "tiny".equals(m.get("videoId"))).first()
                .satisfies(m -> assertThat(m).containsEntry("ranked", false).containsEntry("loops", true));
    }

    @Test
    void recommendsMoreLikeTheBestConverterAndWarnsAboutViewsWithoutSubscribers() {
        List<Map<String, Object>> recs = list(calculator.analyze(shorts(), END), "recommendations");
        assertThat(recs).anySatisfy(rec -> {
            assertThat(rec).containsEntry("area", "CONVERSION");
            assertThat((String) rec.get("finding")).contains("Short conv").contains("10.0 subscribers per 1,000 views").contains("5.0×");
        });
        assertThat(recs).anySatisfy(rec -> assertThat(rec).containsEntry("area", "VIEWS_WITHOUT_SUBSCRIBERS"));
    }

    @Test
    void groupsByLengthAndFlagsLowWatchPercentage() {
        Map<String, Object> r = calculator.analyze(shorts(), END);
        List<Map<String, Object>> lengths = list(r, "lengths");
        assertThat(lengths).extracting(m -> m.get("label")).containsExactly("16–30s", "46–60s");
        // 16–30s has 3 ranked Shorts (conv, a, b); 46–60s has only 2, so it cannot be "best".
        assertThat(lengths.get(0)).containsEntry("shorts", 3).containsEntry("best", true);
        // Median watched is 71%: not under 70, so no HOOK warning yet.
        assertThat(list(r, "recommendations")).noneMatch(rec -> "HOOK".equals(rec.get("area")));
        assertThat(list(r, "earlySwipes").get(0)).containsEntry("videoId", "c");
    }

    @Test
    void countsShortsPerWeekAndFlagsGaps() {
        Map<String, Object> r = calculator.analyze(shorts(), END);
        List<Map<String, Object>> weeks = list(r, "cadence");
        assertThat(weeks).hasSize(8);
        assertThat(weeks.get(7)).containsEntry("shorts", 1L);   // "tiny", 3 days old
        // Posted in 3 of the last 4 weeks (ages 20, 10 and 3 days): steady enough.
        assertThat(list(r, "recommendations")).noneMatch(rec -> "CONSISTENCY".equals(rec.get("area")));
        // Only one Short in the last 4 weeks: flag it.
        List<ShortStats> gappy = List.of(s("o1", 60, 30, 3_000, 80, 6), s("o2", 50, 30, 2_000, 80, 4), s("o3", 40, 30, 2_500, 80, 5), s("new", 5, 30, 1_000, 80, 2));
        assertThat(list(calculator.analyze(gappy, END), "recommendations")).anySatisfy(rec -> {
            assertThat(rec).containsEntry("area", "CONSISTENCY");
            assertThat((String) rec.get("finding")).contains("1 of the last 4 weeks");
        });
    }

    @Test
    void needsAFewRankedShortsBeforeGivingAdvice() {
        Map<String, Object> r = calculator.analyze(List.of(s("x", 5, 30, 500, 80, 2), s("y", 4, 30, 50, 80, 0)), END);
        assertThat(list(r, "recommendations")).extracting(m -> m.get("area")).containsExactly("MORE_DATA");
    }
}
