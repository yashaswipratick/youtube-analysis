package com.youtube.analytics.service.checkup;

import com.youtube.analytics.model.YouTubeReachReportResult;
import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeReachReportingService;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.checkup.UploadCheckupCalculator.VideoStats;
import com.youtube.analytics.service.progress.ProgressStore;
import com.youtube.analytics.service.uploads.ChannelUploadsService;
import com.youtube.analytics.service.uploads.ChannelUploadsService.Upload;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * New-upload check-up: compares one upload with the creator's earlier uploads of the same
 * format at the same age (days since publishing), and says where it is losing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UploadCheckupService {

    /** YouTube Analytics usually has a day's data about two days later. */
    static final int DATA_LAG_DAYS = 2;
    static final int MAX_AGE_DAYS = 28;
    private static final int RECENT_UPLOADS = 40;
    private static final int MAX_PEERS = 12;

    private final ChannelUploadsService channelUploads;
    private final YouTubeStudioReportsService reportsService;
    private final YouTubeReachReportingService reachReportingService;
    private final ProgressStore progressStore;
    private final UploadCheckupCalculator calculator = new UploadCheckupCalculator();

    public Map<String, Object> checkup(String videoId) {
        return checkup(videoId, null);
    }

    /** With an owner, impressions and click-through rate typed in from YouTube Studio fill in for a missing reach report. */
    public Map<String, Object> checkup(String videoId, String ownerId) {
        LocalDate today = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE);
        LocalDate dataEnd = today.minusDays(DATA_LAG_DAYS);
        List<Upload> uploads = channelUploads.recentUploads(RECENT_UPLOADS);
        if (uploads.isEmpty()) throw new IllegalStateException("No uploads were found on your channel.");

        Upload target = videoId == null || videoId.isBlank()
                ? uploads.stream().filter(u -> !u.isShort()).findFirst().orElse(uploads.get(0))
                : uploads.stream().filter(u -> u.videoId().equals(videoId.trim())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That video is not one of your " + RECENT_UPLOADS + " most recent uploads."));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("video", uploadRow(target));
        result.put("recentUploads", uploads.stream().map(this::uploadRow).toList());
        result.put("dataThrough", dataEnd.toString());

        LocalDate windowEnd = min(target.publishedOn().plusDays(MAX_AGE_DAYS - 1), dataEnd);
        int ageDays = (int) ChronoUnit.DAYS.between(target.publishedOn(), windowEnd) + 1;
        if (ageDays < 1) {
            result.put("status", "TOO_EARLY");
            result.put("message", "YouTube Analytics needs about " + DATA_LAG_DAYS + " days to report a new video. Check back on "
                    + target.publishedOn().plusDays(DATA_LAG_DAYS) + ".");
            return result;
        }
        result.put("status", "READY");
        result.put("window", Map.of("startDate", target.publishedOn().toString(), "endDate", windowEnd.toString(),
                "ageDays", ageDays, "complete", ageDays == MAX_AGE_DAYS));

        // Earlier uploads of the same format that were at least this old by the data cut-off.
        List<Upload> peers = uploads.stream()
                .filter(u -> !u.videoId().equals(target.videoId()) && u.isShort() == target.isShort())
                .filter(u -> u.publishedOn().isBefore(target.publishedOn()) || u.publishedOn().equals(target.publishedOn()))
                .filter(u -> !u.publishedOn().plusDays(ageDays - 1).isAfter(dataEnd))
                .limit(MAX_PEERS).toList();

        Map<String, YouTubeReachReportingService.DateRange> ranges = new LinkedHashMap<>();
        ranges.put(target.videoId(), new YouTubeReachReportingService.DateRange(target.publishedOn(), windowEnd));
        peers.forEach(p -> ranges.put(p.videoId(), new YouTubeReachReportingService.DateRange(p.publishedOn(), p.publishedOn().plusDays(ageDays - 1))));
        Map<String, YouTubeReachReportResult> reach;
        try {
            reach = reachReportingService.getVideoReachForRanges(ranges);
        } catch (RuntimeException ex) {
            log.debug("Reach reports unavailable: {}", ex.getMessage());
            reach = Map.of();
        }

        VideoStats targetStats = stats(target, target.publishedOn(), windowEnd, reach);
        Map<String, Object> manual = targetStats.impressions() == null ? manualReach(ownerId, target.videoId()) : null;
        if (manual != null) {
            Long impressions = Objects.equals(asLong(manual.get("ageDays")), (long) ageDays) ? asLong(manual.get("impressions")) : null;
            targetStats = targetStats.withReach(impressions, asDouble(manual.get("clickThroughRate")));
        }
        if (targetStats.views() == 0 && ageDays <= 3) {
            result.put("status", "TOO_EARLY");
            result.put("message", "YouTube Analytics has not reported views for this video yet. It usually takes " + DATA_LAG_DAYS + "–3 days.");
            return result;
        }
        List<VideoStats> peerStats = new ArrayList<>();
        for (Upload p : peers) {
            try {
                peerStats.add(stats(p, p.publishedOn(), p.publishedOn().plusDays(ageDays - 1), reach));
            } catch (RuntimeException ex) {
                log.debug("Skipping peer {}: {}", p.videoId(), ex.getMessage());
            }
        }
        result.putAll(calculator.compare(targetStats, peerStats, ageDays));
        result.put("trafficSources", trafficSources(target, windowEnd));
        boolean reachReady = targetStats.clickThroughRate() != null;
        result.put("reachAvailable", reachReady);
        result.put("reachSource", manual != null ? "MANUAL" : reachReady ? "REPORTING_API" : null);
        if (manual != null) result.put("manualReach", manual);

        List<String> notes = new ArrayList<>();
        notes.add("Compared with your " + peerStats.size() + " most recent " + (target.isShort() ? "Shorts" : "long-form videos")
                + " over their first " + ageDays + " day" + (ageDays == 1 ? "" : "s") + ", so older and newer videos are measured at the same age.");
        if (manual != null) {
            notes.add("Impressions and click-through rate were typed in from YouTube Studio" + (manual.get("ageDays") == null ? "" : " for the first " + manual.get("ageDays") + " days")
                    + ". Your other videos have no click-through data here, so it is judged against YouTube's typical 2–10% range.");
        } else if (!reachReady) {
            Map<String, Object> status = reachStatus();
            result.put("reachStatus", status);
            notes.add("Impressions and click-through rate are missing: " + status.getOrDefault("message", "the Reporting API has no data for this video yet.")
                    + " You can type them in from YouTube Studio meanwhile.");
        }
        notes.add("Analytics days follow Pacific Time and are reported about " + DATA_LAG_DAYS + " days late; data runs through " + dataEnd + ".");
        result.put("notes", notes);
        return result;
    }

    // ---- data -----------------------------------------------------------------------------

    /**
     * Saves impressions and click-through rate copied from YouTube Studio for one of your videos.
     * {@code clickThroughRatePercent} is as Studio shows it (1.26 for 1.26%); it is stored as a fraction.
     */
    public Map<String, Object> saveManualReach(String ownerId, String videoId, Long impressions, Double clickThroughRatePercent, Integer ageDays) {
        if (ownerId == null) throw new IllegalArgumentException("Sign in to save numbers from YouTube Studio.");
        if (videoId == null || videoId.isBlank()) throw new IllegalArgumentException("A video is required.");
        if (clickThroughRatePercent == null || clickThroughRatePercent < 0 || clickThroughRatePercent > 100)
            throw new IllegalArgumentException("Click-through rate must be a percentage between 0 and 100, as YouTube Studio shows it.");
        if (impressions != null && impressions < 0) throw new IllegalArgumentException("Impressions cannot be negative.");
        if (ageDays != null && (ageDays < 1 || ageDays > MAX_AGE_DAYS)) throw new IllegalArgumentException("Days must be between 1 and " + MAX_AGE_DAYS + ".");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("impressions", impressions);
        m.put("clickThroughRate", Math.round(clickThroughRatePercent * 100) / 10_000.0);
        m.put("ageDays", ageDays);
        m.put("enteredOn", LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE).toString());
        progressStore.save(ownerId, ProgressStore.Kind.MANUAL_REACH, videoId.trim(), m);
        return m;
    }

    private Map<String, Object> manualReach(String ownerId, String videoId) {
        if (ownerId == null) return null;
        try {
            return progressStore.get(ownerId, ProgressStore.Kind.MANUAL_REACH, videoId).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("Could not read typed-in reach numbers: {}", ex.getMessage());
            return null;
        }
    }

    private Map<String, Object> reachStatus() {
        try {
            return reachReportingService.status();
        } catch (RuntimeException ex) {
            return Map.of("state", "ERROR", "message", "the Reporting API could not be checked (" + ex.getMessage() + ").");
        }
    }

    private VideoStats stats(Upload u, LocalDate from, LocalDate to, Map<String, YouTubeReachReportResult> reach) {
        Map<String, Object> m = reportsService.videoTotals(u.videoId(), from, to);
        YouTubeReachReportResult r = reach.getOrDefault(u.videoId(), YouTubeReachReportResult.unavailable());
        return new VideoStats(u.videoId(), u.title(), asLong(m.get("views")), asDouble(m.get("estimatedMinutesWatched")),
                asDouble(m.get("averageViewPercentage")), asDouble(m.get("averageViewDuration")), asLong(m.get("subscribersGained")),
                asLong(m.get("likes")), asLong(m.get("comments")), asLong(m.get("shares")),
                r.available() ? r.impressions() : null, r.available() ? asFraction(r.impressionsClickThroughRate()) : null,
                u.durationSeconds());
    }

    /** The report's click-through rate may be a fraction (0.0126) or a percentage (1.26); compare fractions. */
    static Double asFraction(Double ctr) {
        return ctr == null ? null : ctr > 1 ? ctr / 100.0 : ctr;
    }

    private List<Map<String, Object>> trafficSources(Upload target, LocalDate end) {
        try {
            Map<String, Object> traffic = reportsService.trafficSources(target.publishedOn().toString(), end.toString(), target.videoId());
            Object rows = traffic.get("rows");
            if (!(rows instanceof List<?> list)) return List.of();
            long total = list.stream().mapToLong(o -> o instanceof Map<?, ?> row ? asLong(row.get("views")) : 0).sum();
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> row)) continue;
                long views = asLong(row.get("views"));
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("source", String.valueOf(row.get("insightTrafficSourceType")));
                r.put("views", views);
                r.put("sharePercent", total == 0 ? 0 : Math.round(views * 1000.0 / total) / 10.0);
                out.add(r);
            }
            return out;
        } catch (RuntimeException ex) {
            log.debug("Traffic sources unavailable: {}", ex.getMessage());
            return List.of();
        }
    }

    private Map<String, Object> uploadRow(Upload u) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("videoId", u.videoId());
        row.put("title", u.title());
        row.put("publishedOn", u.publishedOn().toString());
        row.put("durationSeconds", u.durationSeconds());
        row.put("format", u.isShort() ? "SHORT" : "LONG_FORM");
        return row;
    }

    private static LocalDate min(LocalDate a, LocalDate b) { return a.isBefore(b) ? a : b; }

    private static long asLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        try { return v == null ? 0 : Long.parseLong(String.valueOf(v)); } catch (NumberFormatException e) { return 0; }
    }

    private static double asDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (NumberFormatException e) { return 0; }
    }
}
