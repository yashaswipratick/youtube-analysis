package com.youtube.analytics.service.shorts;

import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.shorts.ShortsCoachCalculator.ShortStats;
import com.youtube.analytics.service.uploads.ChannelUploadsService;
import com.youtube.analytics.service.uploads.ChannelUploadsService.Upload;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Shorts Coach: what turns your Shorts' viewers into subscribers. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShortsCoachService {

    static final int DATA_LAG_DAYS = 2;
    private static final int UPLOADS_SCANNED = 150;
    private static final int MAX_SHORTS = 60;
    private static final int TRAFFIC_DAYS = 90;

    private final ChannelUploadsService channelUploads;
    private final YouTubeStudioReportsService reportsService;
    private final ShortsCoachCalculator calculator = new ShortsCoachCalculator();

    public Map<String, Object> coach() {
        LocalDate dataEnd = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE).minusDays(DATA_LAG_DAYS);
        List<Upload> all = channelUploads.recentUploads(UPLOADS_SCANNED).stream().filter(Upload::isShort).toList();
        List<Upload> shorts = all.stream().filter(u -> !u.publishedOn().isAfter(dataEnd)).limit(MAX_SHORTS).toList();
        int tooNew = (int) all.stream().filter(u -> u.publishedOn().isAfter(dataEnd)).count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dataThrough", dataEnd.toString());
        if (shorts.isEmpty()) {
            result.put("status", "NO_SHORTS");
            result.put("message", tooNew > 0 ? "Your Shorts are too new: YouTube Analytics reports them about " + DATA_LAG_DAYS + " days after publishing."
                    : "No Shorts (videos up to 3 minutes) were found among your last " + UPLOADS_SCANNED + " uploads.");
            return result;
        }
        LocalDate from = shorts.stream().map(Upload::publishedOn).min(LocalDate::compareTo).orElseThrow();
        Map<String, Map<String, Object>> totals = reportsService.totalsByVideo(shorts.stream().map(Upload::videoId).toList(), from, dataEnd)
                .stream().collect(Collectors.toMap(r -> String.valueOf(r.get("video")), Function.identity(), (a, b) -> a));
        List<ShortStats> stats = new ArrayList<>();
        for (Upload u : shorts) {
            Map<String, Object> m = totals.getOrDefault(u.videoId(), Map.of());
            stats.add(new ShortStats(u.videoId(), u.title(), u.publishedOn(), u.durationSeconds(), asLong(m.get("views")),
                    asDouble(m.get("averageViewPercentage")), asDouble(m.get("averageViewDuration")), asLong(m.get("subscribersGained")),
                    asLong(m.get("likes")), asLong(m.get("comments")), asLong(m.get("shares"))));
        }
        result.put("status", "READY");
        result.putAll(calculator.analyze(stats, dataEnd));
        result.put("trafficSources", traffic(shorts, dataEnd));
        List<String> notes = new ArrayList<>();
        notes.add("Your " + shorts.size() + " most recent Shorts (videos up to 3 minutes), with totals from publishing through " + dataEnd + ".");
        notes.add("Rankings and medians leave out Shorts with fewer than " + ShortsCoachCalculator.MIN_VIEWS + " views, whose rates are mostly noise.");
        notes.add("YouTube Studio's \"viewed vs swiped away\" figure is not available through the YouTube Analytics API; average percentage viewed is the closest measure.");
        if (tooNew > 0) notes.add(tooNew + " Short" + (tooNew == 1 ? " is" : "s are") + " too new to have analytics yet.");
        result.put("notes", notes);
        return result;
    }

    private List<Map<String, Object>> traffic(List<Upload> shorts, LocalDate dataEnd) {
        try {
            List<Map<String, Object>> rows = reportsService.trafficSourcesForVideos(
                    shorts.stream().map(Upload::videoId).limit(200).toList(), dataEnd.minusDays(TRAFFIC_DAYS - 1), dataEnd);
            long total = rows.stream().mapToLong(r -> asLong(r.get("views"))).sum();
            return rows.stream().map(r -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("source", String.valueOf(r.get("insightTrafficSourceType")));
                out.put("views", asLong(r.get("views")));
                out.put("sharePercent", total == 0 ? 0 : Math.round(asLong(r.get("views")) * 1000.0 / total) / 10.0);
                return out;
            }).toList();
        } catch (RuntimeException ex) {
            log.debug("Shorts traffic sources unavailable: {}", ex.getMessage());
            return List.of();
        }
    }

    private static long asLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        try { return v == null ? 0 : Long.parseLong(String.valueOf(v)); } catch (NumberFormatException e) { return 0; }
    }

    private static double asDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (NumberFormatException e) { return 0; }
    }
}
