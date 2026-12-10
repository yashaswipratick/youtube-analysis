package com.youtube.analytics.service.growth;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure calculation of progress toward a subscriber goal (1M by default) from the current
 * subscriber count and daily net subscriber changes. No API calls, so it is unit-testable.
 *
 * <p>Past subscriber counts are reconstructed backwards from today's count by subtracting
 * later daily net changes. Linear projections assume the recent daily pace continues;
 * compound projections assume the recent monthly growth rate continues.
 */
public class GrowthMilestoneCalculator {

    public static final long DEFAULT_GOAL = 1_000_000L;
    private static final double DAYS_PER_MONTH = 30.4375;
    private static final long[] MILESTONES = {1_000, 10_000, 100_000, 500_000, 1_000_000};

    public record DailyChange(LocalDate day, long gained, long lost) {
        public long net() { return gained - lost; }
    }

    public Map<String, Object> calculate(long currentSubscribers, List<DailyChange> history,
                                         LocalDate today, long goal, LocalDate targetDate) {
        if (goal <= 0) throw new IllegalArgumentException("goal must be positive");
        List<DailyChange> days = history == null ? List.of()
                : history.stream().sorted(Comparator.comparing(DailyChange::day)).toList();
        LocalDate dataEnd = days.isEmpty() ? today : days.get(days.size() - 1).day();

        Map<String, Object> result = new LinkedHashMap<>();
        long remaining = Math.max(0, goal - currentSubscribers);
        result.put("goal", goal);
        result.put("currentSubscribers", currentSubscribers);
        result.put("remaining", remaining);
        result.put("progressPercent", round(Math.min(100.0, currentSubscribers * 100.0 / goal), 3));
        result.put("goalReached", remaining == 0);
        result.put("dataEndDate", days.isEmpty() ? null : dataEnd.toString());

        Map<String, Object> pace = new LinkedHashMap<>();
        pace.put("last28Days", windowPace(days, dataEnd, 28));
        pace.put("last90Days", windowPace(days, dataEnd, 90));
        pace.put("last365Days", windowPace(days, dataEnd, 365));
        result.put("pace", pace);

        // The 90-day window drives projections: long enough to smooth out one viral video,
        // short enough to reflect the channel's current trajectory.
        Map<String, Object> basis = windowPace(days, dataEnd, 90);
        Double perDay = (Double) basis.get("netPerDay");
        long net90 = ((Number) basis.get("net")).longValue();
        long days90 = ((Number) basis.get("daysCovered")).longValue();
        long startCount = currentSubscribers - net90;
        Double monthlyRate = days90 > 0 && startCount > 0 && currentSubscribers > 0
                ? Math.pow((double) currentSubscribers / startCount, DAYS_PER_MONTH / days90) - 1 : null;
        result.put("monthlyGrowthRatePercent", monthlyRate == null ? null : round(monthlyRate * 100, 2));
        result.put("projectionBasis", "Last " + days90 + " days of daily subscriber changes up to " + dataEnd);

        Map<String, Object> projections = new LinkedHashMap<>();
        projections.put("linear", projection(remaining, linearDays(remaining, perDay), today,
                "If you keep gaining the same number of subscribers per day as in the last 90 days."));
        projections.put("compound", projection(remaining, compoundDays(currentSubscribers, goal, monthlyRate), today,
                "If the channel keeps growing by the same percentage each month as in the last 90 days."));
        result.put("projections", projections);

        if (targetDate != null) result.put("target", target(currentSubscribers, goal, remaining, perDay, today, targetDate));

        List<Map<String, Object>> milestones = new ArrayList<>();
        for (long m : MILESTONES) {
            if (m > goal) continue;
            milestones.add(milestone(m, currentSubscribers, perDay, monthlyRate, today));
        }
        if (milestones.stream().noneMatch(m -> ((Number) m.get("target")).longValue() == goal)) {
            milestones.add(milestone(goal, currentSubscribers, perDay, monthlyRate, today));
        }
        result.put("milestones", milestones);
        result.put("monthlyHistory", monthlyHistory(days, currentSubscribers));
        return result;
    }

    private Map<String, Object> windowPace(List<DailyChange> days, LocalDate dataEnd, int windowDays) {
        LocalDate start = dataEnd.minusDays(windowDays - 1L);
        List<DailyChange> window = days.stream().filter(d -> !d.day().isBefore(start)).toList();
        long gained = window.stream().mapToLong(DailyChange::gained).sum();
        long lost = window.stream().mapToLong(DailyChange::lost).sum();
        long covered = window.isEmpty() ? 0 : ChronoUnit.DAYS.between(
                window.get(0).day().isBefore(start) ? start : window.get(0).day(), dataEnd) + 1;
        Map<String, Object> pace = new LinkedHashMap<>();
        pace.put("gained", gained);
        pace.put("lost", lost);
        pace.put("net", gained - lost);
        pace.put("daysCovered", covered);
        pace.put("netPerDay", covered == 0 ? null : round((gained - lost) / (double) covered, 2));
        pace.put("netPerMonth", covered == 0 ? null : round((gained - lost) / (double) covered * DAYS_PER_MONTH, 0));
        return pace;
    }

    private Double linearDays(long remaining, Double perDay) {
        if (remaining == 0) return 0.0;
        return perDay == null || perDay <= 0 ? null : remaining / perDay;
    }

    private Double compoundDays(long current, long goal, Double monthlyRate) {
        if (current >= goal) return 0.0;
        if (monthlyRate == null || monthlyRate <= 0 || current <= 0) return null;
        return Math.log((double) goal / current) / Math.log(1 + monthlyRate) * DAYS_PER_MONTH;
    }

    private Map<String, Object> projection(long remaining, Double days, LocalDate today, String assumption) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("assumption", assumption);
        if (days == null) {
            p.put("reachable", false);
            p.put("note", remaining == 0 ? "Goal reached." : "Not reachable at the current pace: subscriber growth is flat or negative.");
            return p;
        }
        p.put("reachable", true);
        p.put("days", Math.round(days));
        p.put("years", round(days / 365.25, 1));
        p.put("date", safeDate(today, days));
        return p;
    }

    private Map<String, Object> target(long current, long goal, long remaining, Double perDay,
                                       LocalDate today, LocalDate targetDate) {
        Map<String, Object> t = new LinkedHashMap<>();
        long daysLeft = ChronoUnit.DAYS.between(today, targetDate);
        t.put("targetDate", targetDate.toString());
        t.put("daysLeft", daysLeft);
        if (daysLeft <= 0) {
            t.put("note", "The target date is not in the future.");
            return t;
        }
        double requiredPerDay = remaining / (double) daysLeft;
        double monthsLeft = daysLeft / DAYS_PER_MONTH;
        t.put("requiredNetPerDay", round(requiredPerDay, 1));
        t.put("requiredNetPerMonth", round(requiredPerDay * DAYS_PER_MONTH, 0));
        t.put("requiredMonthlyGrowthRatePercent", current > 0 && remaining > 0
                ? round((Math.pow((double) goal / current, 1 / monthsLeft) - 1) * 100, 2) : null);
        t.put("currentNetPerDay", perDay);
        t.put("onTrack", remaining == 0 || (perDay != null && perDay >= requiredPerDay));
        t.put("paceMultipleNeeded", perDay == null || perDay <= 0 || remaining == 0 ? null : round(requiredPerDay / perDay, 1));
        return t;
    }

    private Map<String, Object> milestone(long target, long current, Double perDay, Double monthlyRate, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        long remaining = Math.max(0, target - current);
        m.put("target", target);
        m.put("reached", remaining == 0);
        m.put("remaining", remaining);
        if (remaining > 0) {
            Double linear = linearDays(remaining, perDay);
            Double compound = compoundDays(current, target, monthlyRate);
            m.put("linearDate", linear == null ? null : safeDate(today, linear));
            m.put("compoundDate", compound == null ? null : safeDate(today, compound));
        }
        return m;
    }

    /** Month-end subscriber counts reconstructed backwards from today's count. */
    private List<Map<String, Object>> monthlyHistory(List<DailyChange> days, long current) {
        TreeMap<YearMonth, Long> netByMonth = new TreeMap<>();
        days.forEach(d -> netByMonth.merge(YearMonth.from(d.day()), d.net(), Long::sum));
        List<Map<String, Object>> history = new ArrayList<>();
        long countAtEnd = current;
        for (YearMonth month : netByMonth.descendingKeySet()) {
            long net = netByMonth.get(month);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", month.toString());
            row.put("net", net);
            row.put("subscribersAtEnd", countAtEnd);
            history.add(0, row);
            countAtEnd -= net;
        }
        return history;
    }

    private String safeDate(LocalDate today, double days) {
        // Cap at 200 years so absurdly slow paces still return a readable answer.
        return days > 73_000 ? null : today.plusDays(Math.round(days)).toString();
    }

    private static double round(double value, int places) {
        double scale = Math.pow(10, places);
        return Math.round(value * scale) / scale;
    }
}
