package com.youtube.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.youtube.analytics.exception.YouTubeAnalyticsApiException;
import com.youtube.analytics.model.VideoMeta;
import com.youtube.analytics.model.YouTubeAnalyticsApiResponse;
import com.youtube.analytics.model.YouTubeAnalyticsColumnHeader;
import com.youtube.analytics.model.YouTubeReachReportResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

import java.io.BufferedReader;
import java.io.StringReader;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.DayOfWeek;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Dedicated YouTube Studio reports. This service uses official YouTube Analytics v2 and
 * YouTube Reporting v1; metrics unavailable through those APIs are described, not synthesized.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YouTubeStudioReportsService {

    private static final String ANALYTICS_BASE = "https://youtubeanalytics.googleapis.com/v2/reports";
    private static final String CHANNEL = "channel==MINE";
    private static final ZoneId YOUTUBE_REPORTING_ZONE = ZoneId.of("America/Los_Angeles");
    private static final Set<String> TREND_METRICS = Set.of(
            "views", "engagedViews", "estimatedMinutesWatched", "averageViewDuration",
            "averageViewPercentage", "likes", "comments", "shares", "subscribersGained",
            "subscribersLost", "uniques", "viewerPercentage", "cardImpressions", "cardClicks",
            "cardClickRate", "cardTeaserImpressions", "cardTeaserClicks",
            "cardTeaserClickRate", "videosAddedToPlaylists", "videosRemovedFromPlaylists",
            "annotationImpressions", "annotationClicks", "annotationClickThroughRate",
            "annotationClosableImpressions", "annotationCloses", "annotationCloseRate",
            "annotationClickableImpressions", "averageTimeInPlaylist", "playlistAverageViewDuration",
            "playlistEstimatedMinutesWatched", "playlistSaves", "playlistStarts", "playlistViews",
            "viewsPerPlaylistStart", "dislikes", "redViews", "estimatedRedMinutesWatched");
    private static final List<String> OVERVIEW_METRICS = List.of(
            "views", "estimatedMinutesWatched", "subscribersGained", "subscribersLost",
            "averageViewDuration", "averageViewPercentage", "likes", "comments", "shares");
    private static final List<String> PERFORMANCE_METRICS = List.of(
            "views", "averageViewDuration", "averageViewPercentage", "subscribersGained", "shares");

    private final WebClient youTubeWebClient;
    private final YouTubeDataService youTubeDataService;
    private final YouTubeReachReportingService reachReportingService;

    public Map<String, Object> overview(String startDate, String endDate) {
        DateWindow window = resolveWindow(startDate, endDate);
        Map<String, Object> metrics = firstRow(query(window, OVERVIEW_METRICS, null, null, null, null));
        Map<String, Object> result = envelope(window, "channel overview");
        result.put("metrics", metrics);
        Object gained = metrics.get("subscribersGained");
        Object lost = metrics.get("subscribersLost");
        if (gained instanceof Number g && lost instanceof Number l) {
            metrics.put("netSubscribers", g.longValue() - l.longValue());
        }
        result.put("notes", List.of(
                "The Subscribers headline is represented by subscriber gains, losses and net change for the selected period; current lifetime subscriber count is a separate channel statistic."));
        return result;
    }

    /** Daily channel subscriber gains and losses, oldest first, keyed by "day". */
    public List<Map<String, Object>> dailySubscriberChanges(String startDate, String endDate) {
        DateWindow window = resolveWindow(startDate, endDate);
        return rows(query(window, List.of("subscribersGained", "subscribersLost"), "day", null, "day", null));
    }

    public Map<String, Object> topVideos(String startDate, String endDate, int limit) {
        return topVideos(startDate, endDate, limit, "views");
    }

    /** Ranks channel videos by one of the supported Analytics API top-video sort metrics. */
    public Map<String, Object> topVideos(String startDate, String endDate, int limit, String sortBy) {
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("limit must be between 1 and 50");
        String resolvedSort = sortBy == null || sortBy.isBlank() ? "views" : sortBy.trim();
        if (!Set.of("views", "estimatedMinutesWatched", "subscribersGained", "subscribersLost").contains(resolvedSort)) {
            throw new IllegalArgumentException("sortBy must be one of views, estimatedMinutesWatched, subscribersGained, subscribersLost");
        }
        DateWindow window = resolveWindow(startDate, endDate);
        YouTubeAnalyticsApiResponse response = query(window,
                List.of("views", "estimatedMinutesWatched", "averageViewDuration",
                        "averageViewPercentage", "subscribersGained", "subscribersLost", "shares"),
                "video", null, "-" + resolvedSort, limit);
        List<Map<String, Object>> rows = rows(response);
        List<String> ids = rows.stream().map(row -> String.valueOf(row.get("video")))
                .filter(id -> !id.isBlank() && !"null".equals(id)).toList();
        Map<String, VideoMeta> metadata = ids.isEmpty() ? Map.of() : youTubeDataService.getVideoMeta(ids);
        rows.forEach(row -> {
            String id = String.valueOf(row.get("video"));
            VideoMeta meta = metadata.get(id);
            if (meta != null) {
                row.put("title", meta.getTitle());
                row.put("publishedAt", meta.getPublishedAt());
            }
        });
        Map<String, Object> result = envelope(window, "top videos");
        result.put("limit", limit);
        result.put("sortBy", resolvedSort);
        result.put("sort", "-" + resolvedSort);
        result.put("rows", rows);
        return result;
    }

    public Map<String, Object> compareVideos(String startDate, String endDate, List<String> videoIds, List<String> metrics) {
        if (videoIds == null || videoIds.isEmpty() || videoIds.size() > 50) {
            throw new IllegalArgumentException("videoIds must contain between 1 and 50 video IDs");
        }
        videoIds.forEach(AnalyticsRequestValidator::validateVideoId);
        List<String> resolvedMetrics = resolveMetrics(metrics, List.of(
                "views", "estimatedMinutesWatched", "averageViewDuration",
                "averageViewPercentage", "likes", "comments", "shares",
                "subscribersGained", "subscribersLost"));
        DateWindow window = resolveWindow(startDate, endDate);
        YouTubeAnalyticsApiResponse response = query(window, resolvedMetrics, "video",
                "video==" + String.join(",", videoIds), "-views", 50);
        List<Map<String, Object>> rows = rows(response);
        Map<String, VideoMeta> metadata = youTubeDataService.getVideoMeta(videoIds);
        rows.forEach(row -> {
            VideoMeta meta = metadata.get(String.valueOf(row.get("video")));
            if (meta != null) {
                row.put("title", meta.getTitle());
                row.put("publishedAt", meta.getPublishedAt());
            }
        });
        Map<String, Object> result = envelope(window, "video comparison");
        result.put("metrics", resolvedMetrics);
        result.put("rows", rows);
        result.put("requestedVideoIds", videoIds);
        return result;
    }

    public Map<String, Object> audience(String startDate, String endDate, String videoId) {
        if (videoId != null && !videoId.isBlank()) AnalyticsRequestValidator.validateVideoId(videoId);
        DateWindow window = resolveWindow(startDate, endDate);
        String filter = videoId == null || videoId.isBlank() ? null : "video==" + videoId;
        Object subscribed;
        Object demographics;
        Object uniqueViewers;
        try {
            subscribed = rows(query(window, List.of("views", "estimatedMinutesWatched"),
                    "subscribedStatus", filter, "-views", 20));
        } catch (RuntimeException ex) {
            subscribed = List.of();
        }
        try {
            demographics = rows(query(window, List.of("viewerPercentage"),
                    "ageGroup,gender", filter, "-viewerPercentage", 50));
        } catch (RuntimeException ex) {
            demographics = List.of();
        }
        List<Map<String, Object>> uniqueViewersByDay;
        String uniqueViewersStatus;
        try {
            uniqueViewersByDay = rows(query(window, List.of("uniques"),
                    "day", filter, "day", 200));
            uniqueViewersStatus = uniqueViewersByDay.isEmpty() ? "EMPTY" : "AVAILABLE";
            uniqueViewers = window.startDate().equals(window.endDate()) && !uniqueViewersByDay.isEmpty()
                    ? uniqueViewersByDay.get(0).get("uniques") : null;
        } catch (RuntimeException ex) {
            uniqueViewersByDay = List.of();
            uniqueViewers = null;
            uniqueViewersStatus = "UNAVAILABLE";
        }

        Map<String, Object> result = envelope(window, "audience reports");
        result.put("uniqueViewers", uniqueViewers);
        result.put("uniqueViewersByDay", uniqueViewersByDay);
        result.put("uniqueViewersStatus", uniqueViewersStatus);
        result.put("uniqueViewersNote", window.startDate().equals(window.endDate())
                ? "Unique viewers is reported for the selected day."
                : "Unique viewers is queried with the required day dimension. Daily unique viewers are not additive, so uniqueViewers is null for multi-day ranges; use uniqueViewersByDay rather than summing daily values.");
        result.put("watchTimeBySubscribedStatus", subscribed);
        result.put("ageAndGender", demographics);
        result.put("returningViewers", null);
        result.put("returningViewersNote", "Returning viewers is shown in YouTube Studio but is not available as a supported metric in the official YouTube Analytics API v2.");
        result.put("whenViewersAreOnYouTube", null);
        result.put("whenViewersAreOnYouTubeNote", "The audience activity heatmap is not exposed by the official YouTube Analytics API.");
        result.put("otherChannelsAudienceWatches", null);
        result.put("otherVideosAudienceWatches", null);
        result.put("audienceResearchNote", "Other channels/videos watched are Studio audience-research surfaces and are not returned by the official reporting endpoints.");
        return result;
    }

    /**
     * Playlist analytics are available only for playlists owned by the authenticated channel.
     * A playlist filter is required by the official playlist report combinations.
     */
    public Map<String, Object> uploadFrequency(String startDate, String endDate) {
        DateWindow window = resolveWindow(startDate, endDate);
        Map<String, String> publishDates = youTubeDataService.getAllUploadedVideoPublishDates();
        Map<LocalDate, Long> weeklyCounts = new HashMap<>();
        Map<LocalDate, Long> monthlyCounts = new HashMap<>();
        int totalPublishedVideos = 0;

        for (String timestamp : publishDates.values()) {
            LocalDate published = parsePublishDate(timestamp);
            if (published == null || published.isBefore(window.startDate()) || published.isAfter(window.endDate())) continue;
            totalPublishedVideos++;
            LocalDate weekStart = published.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            LocalDate monthStart = published.withDayOfMonth(1);
            weeklyCounts.merge(weekStart, 1L, Long::sum);
            monthlyCounts.merge(monthStart, 1L, Long::sum);
        }

        List<Map<String, Object>> weekly = new ArrayList<>();
        LocalDate week = window.startDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate finalWeek = window.endDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        while (!week.isAfter(finalWeek)) {
            weekly.add(Map.of("periodStart", week.toString(),
                    "periodEnd", week.plusDays(6).toString(),
                    "uploads", weeklyCounts.getOrDefault(week, 0L)));
            week = week.plusWeeks(1);
        }

        List<Map<String, Object>> monthly = new ArrayList<>();
        LocalDate month = window.startDate().withDayOfMonth(1);
        LocalDate finalMonth = window.endDate().withDayOfMonth(1);
        while (!month.isAfter(finalMonth)) {
            monthly.add(Map.of("periodStart", month.toString(),
                    "uploads", monthlyCounts.getOrDefault(month, 0L)));
            month = month.plusMonths(1);
        }

        Map<String, Object> result = envelope(window, "upload frequency");
        result.put("totalPublishedVideosInRange", totalPublishedVideos);
        result.put("weekly", weekly);
        result.put("monthly", monthly);
        long inclusiveDays = ChronoUnit.DAYS.between(window.startDate(), window.endDate()) + 1;
        // Normalize over the requested day span rather than bucket count: the first and last
        // week/month buckets are often partial and otherwise bias the average downward.
        result.put("averageUploadsPerWeek", inclusiveDays <= 0 ? 0.0
                : Math.round(totalPublishedVideos * 700.0 / inclusiveDays) / 100.0);
        result.put("averageUploadsPerMonth", inclusiveDays <= 0 ? 0.0
                : Math.round(totalPublishedVideos * (365.2425 / 12.0) * 100.0 / inclusiveDays) / 100.0);
        result.put("weeklyPeriodCount", weekly.size());
        result.put("monthlyPeriodCount", monthly.size());
        result.put("source", "YouTube Data API v3 uploads playlist contentDetails.videoPublishedAt");
        result.put("averageRateBasis", Map.of(
                "daysInRequestedRange", inclusiveDays,
                "weekly", "uploads per 7 calendar days, normalized to the exact inclusive date range",
                "monthly", "uploads per average Gregorian month (365.2425 / 12 days), normalized to the exact inclusive date range"));
        result.put("note", "Weekly periods start Monday. Display buckets may be partial, but averages are normalized to the exact inclusive requested date range instead of dividing by partial bucket count. The uploads playlist publish-date cache refreshes every 30 minutes. This reports publication cadence, not views or engagement.");
        return result;
    }

    public Map<String, Object> formatBreakdown(String startDate, String endDate) {
        DateWindow window = resolveWindow(startDate, endDate);
        YouTubeAnalyticsApiResponse response = query(window,
                List.of("views", "estimatedMinutesWatched", "averageViewDuration", "averageViewPercentage"),
                "creatorContentType", null, "-views", 20);
        Map<String, Object> result = envelope(window, "Shorts/video/live format comparison");
        result.put("rows", rows(response));
        result.put("formatDimension", "creatorContentType");
        result.put("note", "Uses the official creatorContentType dimension. Availability and processing delay depend on the channel and date range.");
        return result;
    }

    public Map<String, Object> trafficSources(String startDate, String endDate, String videoId) {
        if (videoId != null && !videoId.isBlank()) AnalyticsRequestValidator.validateVideoId(videoId);
        DateWindow window = resolveWindow(startDate, endDate);
        String filter = videoId == null || videoId.isBlank() ? null : "video==" + videoId;
        YouTubeAnalyticsApiResponse response = query(window,
                List.of("views", "estimatedMinutesWatched"),
                "insightTrafficSourceType", filter, "-views", 50);
        Map<String, Object> result = envelope(window, "traffic source breakdown");
        result.put("rows", rows(response));
        result.put("videoId", videoId);
        result.put("note", "Traffic source types include Browse features, Suggested videos, YouTube Search, External, Shorts feed and other sources where reportable.");
        return result;
    }

    public Map<String, Object> searchTerms(String startDate, String endDate, int limit) {
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("limit must be between 1 and 50");
        DateWindow window = resolveWindow(startDate, endDate);
        List<String> ids = youTubeDataService.getAllVideoIds();
        Map<String, Long> termViews = new HashMap<>();
        List<List<String>> batches = partition(ids, 500);
        for (List<String> batch : batches) {
            if (batch.isEmpty()) continue;
            try {
                String filter = "video==" + String.join(",", batch) + ";insightTrafficSourceType==YT_SEARCH";
                YouTubeAnalyticsApiResponse response = query(window, List.of("views"),
                        "insightTrafficSourceDetail", filter, "-views", 50);
                for (Map<String, Object> row : rows(response)) {
                    Object detail = row.get("insightTrafficSourceDetail");
                    long views = asLong(row.get("views"));
                    if (detail != null && !String.valueOf(detail).isBlank() && views > 0) {
                        termViews.merge(String.valueOf(detail), views, Long::sum);
                    }
                }
            } catch (RuntimeException ex) {
                log.debug("Unable to fetch a YouTube search terms batch: {}", ex.getMessage());
            }
        }
        List<Map<String, Object>> rows = termViews.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(limit)
                .map(entry -> Map.<String, Object>of("searchTerm", entry.getKey(), "views", entry.getValue()))
                .toList();
        Map<String, Object> result = envelope(window, "YouTube Search terms");
        result.put("limit", limit);
        result.put("rows", rows);
        result.put("note", "This reports searches that generated views for your videos, not all searches happening on YouTube or unmet topic demand.");
        return result;
    }

    public Map<String, Object> videoReach(String videoId, String startDate, String endDate) {
        AnalyticsRequestValidator.validateVideoId(videoId);
        DateWindow window = resolveWindow(startDate, endDate);
        YouTubeReachReportResult reach = reachReportingService.getVideoReach(
                videoId, window.startDate().toString(), window.endDate().toString());
        Map<String, Object> result = envelope(window, "video reach");
        result.put("videoId", videoId);
        result.put("available", reach.available());
        result.put("impressions", reach.impressions());
        result.put("impressionsClickThroughRate", reach.impressionsClickThroughRate());
        if (!reach.available()) {
            result.put("note", "The YouTube Reporting API generates reach reports asynchronously. Impressions and CTR may be null until the report is ready.");
        }
        return result;
    }

    /** One video's totals between two dates (inclusive), for the new-upload check-up. Empty map when there is no data yet. */
    public Map<String, Object> videoTotals(String videoId, LocalDate startDate, LocalDate endDate) {
        AnalyticsRequestValidator.validateVideoId(videoId);
        return firstRow(query(new DateWindow(startDate, endDate), List.of("views", "estimatedMinutesWatched", "averageViewDuration",
                "averageViewPercentage", "subscribersGained", "likes", "comments", "shares"), null, "video==" + videoId, null, null));
    }

    /**
     * The YouTube Studio "Content" table numbers the Analytics API offers for one video. Engaged views and
     * YouTube Premium metrics are asked for separately, so a metric YouTube refuses does not lose the rest;
     * {@code unavailable} lists the ones that failed.
     */
    public Map<String, Object> videoStudioTotals(String videoId, LocalDate startDate, LocalDate endDate) {
        AnalyticsRequestValidator.validateVideoId(videoId);
        DateWindow window = new DateWindow(startDate, endDate);
        String filter = "video==" + videoId;
        Map<String, Object> totals = new LinkedHashMap<>(firstRow(query(window, List.of("views", "estimatedMinutesWatched",
                "averageViewDuration", "averageViewPercentage", "subscribersGained", "subscribersLost", "likes", "dislikes",
                "comments", "shares"), null, filter, null, null)));
        List<String> unavailable = new ArrayList<>();
        for (List<String> optional : List.of(List.of("engagedViews"), List.of("redViews", "estimatedRedMinutesWatched"))) {
            try {
                totals.putAll(firstRow(query(window, optional, null, filter, null, null)));
            } catch (RuntimeException ex) {
                log.debug("Optional metrics {} unavailable for {}: {}", optional, videoId, ex.getMessage());
                unavailable.addAll(optional);
            }
        }
        totals.put("unavailable", unavailable);
        return totals;
    }

    /** Totals for many videos over one date range, one row per video (up to 200 videos per call). */
    public List<Map<String, Object>> totalsByVideo(List<String> videoIds, LocalDate startDate, LocalDate endDate) {
        if (videoIds.isEmpty()) return List.of();
        if (videoIds.size() > 200) throw new IllegalArgumentException("At most 200 videos per call");
        videoIds.forEach(AnalyticsRequestValidator::validateVideoId);
        return rows(query(new DateWindow(startDate, endDate), List.of("views", "estimatedMinutesWatched", "averageViewDuration",
                "averageViewPercentage", "subscribersGained", "likes", "comments", "shares"), "video",
                "video==" + String.join(",", videoIds), "-views", 200));
    }

    /** Traffic source split across a set of videos over one date range. */
    public List<Map<String, Object>> trafficSourcesForVideos(List<String> videoIds, LocalDate startDate, LocalDate endDate) {
        if (videoIds.isEmpty()) return List.of();
        videoIds.forEach(AnalyticsRequestValidator::validateVideoId);
        return rows(query(new DateWindow(startDate, endDate), List.of("views"), "insightTrafficSourceType",
                "video==" + String.join(",", videoIds), "-views", 50));
    }

    public Map<String, Object> recentVideoBenchmarks(int limit) {
        if (limit < 1 || limit > 15) throw new IllegalArgumentException("limit must be between 1 and 15");
        LocalDate today = LocalDate.now(YOUTUBE_REPORTING_ZONE);
        List<String> allIds = youTubeDataService.getAllVideoIds();
        List<String> ids = allIds.stream().limit(limit).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("asOfDate", today.toString());
        result.put("requestedLimit", limit);
        if (ids.isEmpty()) {
            result.put("rows", List.of());
            return result;
        }
        Map<String, VideoMeta> metadata = youTubeDataService.getVideoMeta(ids);
        Map<String, YouTubeReachReportingService.DateRange> first48Ranges = new LinkedHashMap<>();
        Map<String, YouTubeReachReportingService.DateRange> first28Ranges = new LinkedHashMap<>();
        Map<String, DateWindow> validWindows48 = new LinkedHashMap<>();
        Map<String, DateWindow> validWindows28 = new LinkedHashMap<>();
        Map<String, Map<String, Object>> videoRows = new LinkedHashMap<>();

        for (String id : ids) {
            VideoMeta meta = metadata.get(id);
            LocalDate published = parsePublishDate(meta == null ? null : meta.getPublishedAt());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("videoId", id);
            item.put("title", meta == null ? id : meta.getTitle());
            item.put("publishedAt", meta == null ? null : meta.getPublishedAt());
            videoRows.put(id, item);
            if (published == null || published.isAfter(today)) {
                item.put("benchmarkAvailable", false);
                item.put("note", "No valid published date is available for this video.");
                continue;
            }
            LocalDate end48 = minDate(published.plusDays(1), today);
            LocalDate end28 = minDate(published.plusDays(27), today);
            DateWindow window48 = new DateWindow(published, end48);
            DateWindow window28 = new DateWindow(published, end28);
            validWindows48.put(id, window48);
            validWindows28.put(id, window28);
            first48Ranges.put(id, new YouTubeReachReportingService.DateRange(published, end48));
            first28Ranges.put(id, new YouTubeReachReportingService.DateRange(published, end28));
            item.put("first48HoursWindow", Map.of("startDate", published.toString(), "endDate", end48.toString()));
            item.put("first48HoursExact", false);
            item.put("first48HoursNote", "YouTube Analytics is date-granular, so this uses the publication date and the following calendar date rather than an exact rolling 48-hour window.");
            item.put("first28DaysWindow", Map.of("startDate", published.toString(), "endDate", end28.toString()));
            item.put("first28DaysComplete", !published.plusDays(27).isAfter(today));
            item.put("benchmarkAvailable", true);
        }

        for (Map.Entry<String, DateWindow> entry : validWindows48.entrySet()) {
            try {
                videoRows.get(entry.getKey()).put("first48Hours", firstRow(query(entry.getValue(), PERFORMANCE_METRICS,
                        null, "video==" + entry.getKey(), null, null)));
            } catch (RuntimeException ex) {
                videoRows.get(entry.getKey()).put("first48Hours", Map.of());
                videoRows.get(entry.getKey()).put("first48HoursAvailable", false);
            }
        }
        for (Map.Entry<String, DateWindow> entry : validWindows28.entrySet()) {
            String id = entry.getKey();
            Map<String, Object> item = videoRows.get(id);
            try {
                item.put("first28Days", firstRow(query(entry.getValue(), PERFORMANCE_METRICS,
                        null, "video==" + id, null, null)));
            } catch (RuntimeException ex) {
                item.put("first28Days", Map.of());
                item.put("first28DaysAvailable", false);
            }
            try {
                YouTubeAnalyticsApiResponse traffic = query(entry.getValue(), List.of("views"),
                        "insightTrafficSourceType", "video==" + id, "-views", 50);
                List<Map<String, Object>> sources = rows(traffic);
                item.put("topTrafficSource", sources.stream().max(Comparator.comparingLong(row -> asLong(row.get("views"))))
                        .map(row -> row.get("insightTrafficSourceType")).orElse(null));
                item.put("trafficSourcesFirst28Days", sources);
            } catch (RuntimeException ex) {
                item.put("topTrafficSource", null);
                item.put("trafficSourcesFirst28Days", List.of());
            }
        }

        Map<String, YouTubeReachReportResult> reach48 = reachReportingService.getVideoReachForRanges(first48Ranges);
        Map<String, YouTubeReachReportResult> reach28 = reachReportingService.getVideoReachForRanges(first28Ranges);
        videoRows.forEach((id, item) -> {
            YouTubeReachReportResult first48 = reach48.getOrDefault(id, YouTubeReachReportResult.unavailable());
            YouTubeReachReportResult first28 = reach28.getOrDefault(id, YouTubeReachReportResult.unavailable());
            item.put("first48HoursImpressions", first48.impressions());
            item.put("first48HoursCtr", first48.impressionsClickThroughRate());
            item.put("first28DaysImpressions", first28.impressions());
            item.put("first28DaysCtr", first28.impressionsClickThroughRate());
            item.put("reachReportAvailable", first48.available() || first28.available());
            if (!first48.available() && !first28.available()) {
                item.put("reachNote", "Reach data is unavailable yet or the YouTube Reporting API has not generated the required CSV report.");
            }
        });
        result.put("rows", new ArrayList<>(videoRows.values()));
        result.put("notes", List.of(
                "For each recent upload, the response includes first-48-hour (date-based approximation) and first-28-day metrics.",
                "Impressions/CTR are read from the asynchronous YouTube Reporting API and may be unavailable until reports are generated.",
                "The upload list is limited to the latest videos returned by the channel's uploads playlist."));
        return result;
    }

    private YouTubeAnalyticsApiResponse query(DateWindow window, List<String> metrics, String dimensions,
                                               String filters, String sort, Integer maxResults) {
        List<String> validatedMetrics = resolveMetrics(metrics, new ArrayList<>(TREND_METRICS));
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(ANALYTICS_BASE)
                .queryParam("ids", CHANNEL)
                .queryParam("startDate", window.startDate())
                .queryParam("endDate", window.endDate())
                .queryParam("metrics", String.join(",", validatedMetrics));
        if (dimensions != null && !dimensions.isBlank()) builder.queryParam("dimensions", dimensions);
        if (filters != null && !filters.isBlank()) builder.queryParam("filters", filters);
        if (sort != null && !sort.isBlank()) builder.queryParam("sort", sort);
        if (maxResults != null) builder.queryParam("maxResults", maxResults);
        URI uri = builder.build().encode().toUri();
        return youTubeWebClient.get().uri(uri).retrieve()
                .onStatus(status -> status.isError(), response ->
                        Mono.error(new YouTubeAnalyticsApiException(response.statusCode())))
                .bodyToMono(YouTubeAnalyticsApiResponse.class).block();
    }

    private List<String> resolveMetrics(List<String> requested, List<String> allowed) {
        List<String> values = (requested == null || requested.isEmpty())
                ? List.of("views")
                : requested.stream().flatMap(item -> item == null ? java.util.stream.Stream.empty()
                        : java.util.Arrays.stream(item.split(",")))
                .map(String::trim).filter(value -> !value.isBlank()).distinct().toList();
        for (String value : values) {
            if (!allowed.contains(value)) throw new IllegalArgumentException("Unsupported YouTube Analytics metric: " + value);
        }
        if (values.isEmpty()) throw new IllegalArgumentException("At least one metric is required");
        return values;
    }

    private List<Map<String, Object>> rows(YouTubeAnalyticsApiResponse response) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (response == null || response.getColumnHeaders() == null || response.getRows() == null) return rows;
        for (List<Object> row : response.getRows()) {
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < response.getColumnHeaders().size() && i < row.size(); i++) {
                String name = response.getColumnHeaders().get(i).getName();
                if (name != null) values.put(name, row.get(i));
            }
            rows.add(values);
        }
        return rows;
    }

    private Map<String, Object> firstRow(YouTubeAnalyticsApiResponse response) {
        List<Map<String, Object>> rows = rows(response);
        return rows.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(rows.get(0));
    }

    private Map<String, Object> envelope(DateWindow window, String report) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("report", report);
        result.put("startDate", window.startDate().toString());
        result.put("endDate", window.endDate().toString());
        return result;
    }

    private DateWindow resolveWindow(String startDate, String endDate) {
        LocalDate today = LocalDate.now(YOUTUBE_REPORTING_ZONE);
        LocalDate end = endDate == null || endDate.isBlank() ? today : AnalyticsRequestValidator.parseDate("endDate", endDate);
        LocalDate start = startDate == null || startDate.isBlank() ? end.minusDays(27) : AnalyticsRequestValidator.parseDate("startDate", startDate);
        if (start.isAfter(end)) throw new IllegalArgumentException("startDate must be on or before endDate");
        if (end.isAfter(today)) throw new IllegalArgumentException("endDate must not be in the future");
        return new DateWindow(start, end);
    }

    private long asLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        try { return Long.parseLong(String.valueOf(value)); } catch (RuntimeException ex) { return 0L; }
    }

    private LocalDate parsePublishDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Instant.parse(value).atZone(YOUTUBE_REPORTING_ZONE).toLocalDate(); }
        catch (RuntimeException ignored) {
            try { return LocalDate.parse(value.substring(0, Math.min(value.length(), 10))); }
            catch (RuntimeException ex) { return null; }
        }
    }

    private LocalDate minDate(LocalDate left, LocalDate right) {
        return left.isBefore(right) ? left : right;
    }

    private <T> List<List<T>> partition(List<T> items, int size) {
        List<List<T>> result = new ArrayList<>();
        for (int i = 0; i < items.size(); i += size) result.add(items.subList(i, Math.min(i + size, items.size())));
        return result;
    }

    private record DateWindow(LocalDate startDate, LocalDate endDate) {
    }
}
