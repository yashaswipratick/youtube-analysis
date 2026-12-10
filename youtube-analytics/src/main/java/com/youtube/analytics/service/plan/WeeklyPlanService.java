package com.youtube.analytics.service.plan;

import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.checkup.UploadCheckupService;
import com.youtube.analytics.service.growth.GrowthMilestoneService;
import com.youtube.analytics.service.plan.WeeklyPlanBuilder.BestVideo;
import com.youtube.analytics.service.plan.WeeklyPlanBuilder.Publishing;
import com.youtube.analytics.service.progress.ProgressService;
import com.youtube.analytics.service.shorts.ShortsCoachService;
import com.youtube.analytics.service.uploads.ChannelUploadsService;
import com.youtube.analytics.service.uploads.ChannelUploadsService.Upload;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** "This week": one plan built from the tracker, the latest upload's check-up, Shorts Coach and recent publishing. */
@Slf4j
@Service
@RequiredArgsConstructor
public class WeeklyPlanService {

    private final GrowthMilestoneService growthMilestoneService;
    private final UploadCheckupService uploadCheckupService;
    private final ShortsCoachService shortsCoachService;
    private final ChannelUploadsService channelUploads;
    private final YouTubeStudioReportsService reportsService;
    private final ProgressService progressService;
    private final WeeklyPlanBuilder builder = new WeeklyPlanBuilder();

    public Map<String, Object> week(LocalDate targetDate, String ownerId) {
        LocalDate today = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE);
        List<String> unavailable = new ArrayList<>();
        Map<String, Object> milestone = attempt("1M tracker", () -> growthMilestoneService.milestone(null,
                targetDate != null && targetDate.isAfter(today) ? targetDate : null), unavailable);
        Map<String, Object> checkup = attempt("New upload check-up", () -> uploadCheckupService.checkup(null, ownerId), unavailable);
        Map<String, Object> shorts = attempt("Shorts coach", shortsCoachService::coach, unavailable);
        Publishing publishing = attempt("Recent uploads", () -> publishing(today), unavailable);
        BestVideo best = attempt("Top videos", () -> bestVideo(today), unavailable);

        if (checkup != null) progressService.recordCheckup(ownerId, checkup);

        Map<String, Object> plan = builder.build(milestone, checkup, shorts, publishing, best, today);
        plan.put("weekOf", today.toString());
        plan.put("unavailable", unavailable);
        plan.put("doneActionIds", progressService.recordWeek(ownerId, plan));
        return plan;
    }

    private Publishing publishing(LocalDate today) {
        List<Upload> uploads = channelUploads.recentUploads(30);
        LocalDate weekAgo = today.minusDays(6);
        int longs = (int) uploads.stream().filter(u -> !u.isShort() && !u.publishedOn().isBefore(weekAgo)).count();
        int shorts = (int) uploads.stream().filter(u -> u.isShort() && !u.publishedOn().isBefore(weekAgo)).count();
        LocalDate lastLong = uploads.stream().filter(u -> !u.isShort()).map(Upload::publishedOn).findFirst().orElse(null);
        LocalDate lastShort = uploads.stream().filter(Upload::isShort).map(Upload::publishedOn).findFirst().orElse(null);
        return new Publishing(longs, shorts, lastLong, lastShort);
    }

    private BestVideo bestVideo(LocalDate today) {
        LocalDate end = today.minusDays(AnalyticsDateRangeResolver.DEFAULT_REPORTING_LAG_DAYS);
        Object rows = reportsService.topVideos(end.minusDays(89).toString(), end.toString(), 1, "subscribersGained").get("rows");
        if (rows instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> row) {
            Object subs = row.get("subscribersGained");
            return new BestVideo(String.valueOf(row.get("video")), String.valueOf(row.get("title")),
                    subs instanceof Number n ? n.longValue() : 0);
        }
        return null;
    }

    private <T> T attempt(String name, Supplier<T> call, List<String> unavailable) {
        try {
            return call.get();
        } catch (RuntimeException ex) {
            log.debug("{} unavailable for the weekly plan: {}", name, ex.getMessage());
            unavailable.add(name);
            return null;
        }
    }
}
