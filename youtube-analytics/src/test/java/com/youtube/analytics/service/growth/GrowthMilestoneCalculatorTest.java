package com.youtube.analytics.service.growth;

import com.youtube.analytics.service.growth.GrowthMilestoneCalculator.DailyChange;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GrowthMilestoneCalculatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private final GrowthMilestoneCalculator calculator = new GrowthMilestoneCalculator();

    /** One row per day ending three days before today, each with the given gains and losses. */
    private static List<DailyChange> steady(int days, long gained, long lost) {
        List<DailyChange> history = new ArrayList<>();
        LocalDate end = TODAY.minusDays(3);
        for (int i = days - 1; i >= 0; i--) history.add(new DailyChange(end.minusDays(i), gained, lost));
        return history;
    }

    @Test
    @SuppressWarnings("unchecked")
    void computesPaceAndLinearProjectionFromLast90Days() {
        // 12 gained, 2 lost every day -> 10 net per day.
        Map<String, Object> result = calculator.calculate(10_000, steady(365, 12, 2), TODAY, 1_000_000, null);

        assertThat(result.get("remaining")).isEqualTo(990_000L);
        assertThat(result.get("progressPercent")).isEqualTo(1.0);
        Map<String, Object> pace90 = (Map<String, Object>) ((Map<String, Object>) result.get("pace")).get("last90Days");
        assertThat(pace90).containsEntry("net", 900L).containsEntry("daysCovered", 90L).containsEntry("netPerDay", 10.0);

        Map<String, Object> linear = (Map<String, Object>) ((Map<String, Object>) result.get("projections")).get("linear");
        assertThat(linear).containsEntry("reachable", true).containsEntry("days", 99_000L);
        // 99,000 days is beyond the 200-year cap, so no calendar date is given.
        assertThat(linear.get("date")).isNull();
        assertThat(linear.get("years")).isEqualTo(271.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void compoundProjectionUsesMonthlyGrowthRate() {
        // 9,100 subscribers 90 days ago, 10,000 now (+10/day): about 3.2% per month.
        Map<String, Object> result = calculator.calculate(10_000, steady(90, 10, 0), TODAY, 1_000_000, null);

        assertThat((Double) result.get("monthlyGrowthRatePercent")).isBetween(3.1, 3.3);
        Map<String, Object> compound = (Map<String, Object>) ((Map<String, Object>) result.get("projections")).get("compound");
        assertThat(compound).containsEntry("reachable", true);
        // ln(100) / ln(1.032) is about 146 months, roughly 12 years.
        assertThat((Double) compound.get("years")).isBetween(11.5, 13.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void flatOrNegativeGrowthIsNotReachable() {
        Map<String, Object> result = calculator.calculate(5_000, steady(90, 3, 5), TODAY, 1_000_000, null);

        Map<String, Object> projections = (Map<String, Object>) result.get("projections");
        assertThat((Map<String, Object>) projections.get("linear")).containsEntry("reachable", false);
        assertThat((Map<String, Object>) projections.get("compound")).containsEntry("reachable", false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void targetDateGivesRequiredPaceAndOnTrackFlag() {
        LocalDate target = TODAY.plusDays(1_000);
        Map<String, Object> result = calculator.calculate(10_000, steady(90, 10, 0), TODAY, 1_000_000, target);

        Map<String, Object> t = (Map<String, Object>) result.get("target");
        assertThat(t).containsEntry("daysLeft", 1_000L)
                .containsEntry("requiredNetPerDay", 990.0)
                .containsEntry("onTrack", false)
                .containsEntry("paceMultipleNeeded", 99.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void milestonesMarkReachedOnesAndDateTheRest() {
        Map<String, Object> result = calculator.calculate(12_000, steady(90, 100, 0), TODAY, 1_000_000, null);

        List<Map<String, Object>> milestones = (List<Map<String, Object>>) result.get("milestones");
        assertThat(milestones).extracting(m -> m.get("target")).containsExactly(1_000L, 10_000L, 100_000L, 500_000L, 1_000_000L);
        assertThat(milestones.get(1)).containsEntry("reached", true);
        // 88,000 remaining at 100/day = 880 days.
        assertThat(milestones.get(2)).containsEntry("reached", false)
                .containsEntry("linearDate", TODAY.plusDays(880).toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void monthlyHistoryIsReconstructedBackwardsFromTodaysCount() {
        List<DailyChange> history = List.of(
                new DailyChange(LocalDate.of(2026, 10, 15), 30, 0),
                new DailyChange(LocalDate.of(2026, 11, 15), 50, 10),
                new DailyChange(LocalDate.of(2026, 12, 5), 20, 0));
        Map<String, Object> result = calculator.calculate(1_000, history, TODAY, 1_000_000, null);

        List<Map<String, Object>> months = (List<Map<String, Object>>) result.get("monthlyHistory");
        assertThat(months).extracting(m -> m.get("month")).containsExactly("2026-10", "2026-11", "2026-12");
        assertThat(months).extracting(m -> m.get("subscribersAtEnd")).containsExactly(940L, 980L, 1_000L);
    }

    @Test
    void reachedGoalIsReportedAsComplete() {
        Map<String, Object> result = calculator.calculate(1_200_000, steady(30, 100, 0), TODAY, 1_000_000, null);
        assertThat(result).containsEntry("goalReached", true).containsEntry("remaining", 0L).containsEntry("progressPercent", 100.0);
    }
}
