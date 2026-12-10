package com.youtube.analytics.service.growth;

import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeDataService;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.growth.GrowthMilestoneCalculator.DailyChange;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Builds the 1M subscriber tracker for the signed-in channel. */
@Service
@RequiredArgsConstructor
public class GrowthMilestoneService {

    private static final int HISTORY_DAYS = 365;

    private final YouTubeDataService youTubeDataService;
    private final YouTubeStudioReportsService studioReportsService;
    private final GrowthMilestoneCalculator calculator = new GrowthMilestoneCalculator();

    public Map<String, Object> milestone(Long goal, LocalDate targetDate) {
        long resolvedGoal = goal == null ? GrowthMilestoneCalculator.DEFAULT_GOAL : goal;
        if (resolvedGoal < 1_000 || resolvedGoal > 100_000_000) {
            throw new IllegalArgumentException("goal must be between 1,000 and 100,000,000 subscribers");
        }
        LocalDate today = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE);
        if (targetDate != null && !targetDate.isAfter(today)) {
            throw new IllegalArgumentException("targetDate must be in the future");
        }

        Map<String, Object> channel = youTubeDataService.getMyChannelSummary();
        Object count = channel.get("subscriberCount");
        if (!(count instanceof Number current)) {
            throw new IllegalStateException("The channel hides its subscriber count, so progress toward the goal cannot be tracked. Make the count public in YouTube Studio settings.");
        }

        // Analytics data lags behind the live subscriber count; stop at the last reliable day.
        LocalDate dataEnd = today.minusDays(AnalyticsDateRangeResolver.DEFAULT_REPORTING_LAG_DAYS);
        LocalDate dataStart = dataEnd.minusDays(HISTORY_DAYS - 1L);
        List<DailyChange> history = new ArrayList<>();
        for (Map<String, Object> row : studioReportsService.dailySubscriberChanges(dataStart.toString(), dataEnd.toString())) {
            Object day = row.get("day");
            if (day == null) continue;
            history.add(new DailyChange(LocalDate.parse(String.valueOf(day)),
                    asLong(row.get("subscribersGained")), asLong(row.get("subscribersLost"))));
        }

        Map<String, Object> result = calculator.calculate(current.longValue(), history, today, resolvedGoal, targetDate);
        result.put("channel", channel);
        result.put("notes", List.of(
                "The current subscriber count comes from the YouTube Data API; above 1,000 subscribers YouTube rounds it to three significant figures.",
                "Daily gains and losses come from the YouTube Analytics API and lag about " + AnalyticsDateRangeResolver.DEFAULT_REPORTING_LAG_DAYS + " days, so the newest days are not included.",
                "Past counts in the monthly history are reconstructed backwards from today's count, so rounding in today's count carries into them.",
                "Projections extend recent trends; one viral video or a long break changes them a lot."));
        return result;
    }

    private static long asLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        try { return value == null ? 0 : Long.parseLong(String.valueOf(value)); } catch (NumberFormatException e) { return 0; }
    }
}
