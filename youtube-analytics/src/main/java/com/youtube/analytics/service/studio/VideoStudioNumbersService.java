package com.youtube.analytics.service.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.youtube.analytics.model.YouTubeReachReportResult;
import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubePublicApiService;
import com.youtube.analytics.service.YouTubeReachReportingService;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.progress.ProgressStore;
import com.youtube.analytics.service.studio.VideoStudioNumbers.Reach;
import com.youtube.analytics.service.studio.VideoStudioNumbers.Source;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The YouTube Studio "Content" table numbers for one of your videos, for any date range. */
@Slf4j
@Service
@RequiredArgsConstructor
public class VideoStudioNumbersService {

    /** YouTube Analytics usually has a day's data about two days later. */
    static final int DATA_LAG_DAYS = 2;

    private final YouTubePublicApiService publicApi;
    private final YouTubeStudioReportsService reports;
    private final YouTubeReachReportingService reach;
    private final ProgressStore progressStore;
    private final VideoStudioNumbers layout = new VideoStudioNumbers();

    public Map<String, Object> numbers(String videoId, LocalDate startDate, LocalDate endDate, String ownerId) {
        JsonNode video = publicApi.getVideoDetails(videoId);
        String channelId = video.path("channel").path("id").asText("");
        if (!channelId.equals(publicApi.getAuthorizedChannelId())) {
            throw new IllegalArgumentException("This video is on another channel. YouTube only gives these numbers for your own videos.");
        }
        LocalDate published = OffsetDateTime.parse(video.path("publish_date").asText()).atZoneSameInstant(AnalyticsDateRangeResolver.REPORTING_ZONE).toLocalDate();
        LocalDate dataEnd = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE).minusDays(DATA_LAG_DAYS);
        LocalDate start = startDate == null || startDate.isBefore(published) ? published : startDate;
        LocalDate end = endDate == null || endDate.isAfter(dataEnd) ? dataEnd : endDate;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("video", Map.of("videoId", videoId, "title", video.path("title").asText(""), "publishedOn", published.toString()));
        if (end.isBefore(start)) {
            result.put("status", "TOO_EARLY");
            result.put("message", "YouTube Analytics reports a day about " + DATA_LAG_DAYS + " days later. Numbers for this video start on " + published.plusDays(DATA_LAG_DAYS) + ".");
            return result;
        }
        Map<String, Object> totals = reports.videoStudioTotals(videoId, start, end);
        Long lifetime = video.path("view_count_int").isNumber() ? video.path("view_count_int").asLong() : null;

        result.put("status", "READY");
        result.put("range", Map.of("startDate", start.toString(), "endDate", end.toString(), "sincePublished", start.equals(published)));
        result.put("rows", layout.rows(totals, lifetime, reachFor(videoId, start, end, published, ownerId)));
        result.put("notes", List.of(
                "Days follow Pacific Time, like YouTube Studio. Analytics are about " + DATA_LAG_DAYS + " days behind, so the last days Studio shows may be missing here.",
                "Views and engaged views follow YouTube's own definitions, so watch time ÷ views does not equal the average view duration. YouTube Studio shows the same."));
        return result;
    }

    private Reach reachFor(String videoId, LocalDate start, LocalDate end, LocalDate published, String ownerId) {
        try {
            YouTubeReachReportResult r = reach.getVideoReachForRanges(Map.of(videoId, new YouTubeReachReportingService.DateRange(start, end)))
                    .getOrDefault(videoId, YouTubeReachReportResult.unavailable());
            if (r.available()) {
                return new Reach(r.impressions(), VideoStudioNumbers.asFraction(r.impressionsClickThroughRate()), Source.REPORTING_API,
                        "From YouTube's Reporting API for these dates.");
            }
        } catch (RuntimeException ex) {
            log.debug("Reach unavailable for {}: {}", videoId, ex.getMessage());
        }
        Map<String, Object> typed = ownerId == null ? null : progressStore.get(ownerId, ProgressStore.Kind.MANUAL_REACH, videoId).orElse(null);
        if (typed != null && typed.get("clickThroughRate") instanceof Number ctr) {
            Object days = typed.get("ageDays");
            boolean sameDates = start.equals(published) && days instanceof Number d && published.plusDays(d.longValue() - 1).equals(end);
            Long impressions = sameDates && typed.get("impressions") instanceof Number i ? i.longValue() : null;
            return new Reach(impressions, ctr.doubleValue(), Source.TYPED_IN, "Typed in from YouTube Studio for the first " + Objects.toString(days, "?")
                    + " days" + (sameDates ? "." : "; impressions are only shown for exactly those dates."));
        }
        String why;
        try {
            why = Objects.toString(reach.status().get("message"), "");
        } catch (RuntimeException ex) {
            why = "";
        }
        return Reach.missing("Only YouTube's Reporting API has impressions. " + why);
    }
}
