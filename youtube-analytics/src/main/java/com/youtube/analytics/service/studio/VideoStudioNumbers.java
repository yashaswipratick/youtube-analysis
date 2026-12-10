package com.youtube.analytics.service.studio;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure layout of a video's YouTube Studio "Content" table numbers, in Studio's order, saying where
 * each comes from and, when the API cannot supply it, why. Click-through rate is a fraction (0.0126).
 */
public class VideoStudioNumbers {

    public enum Source { ANALYTICS_API, DATA_API, CALCULATED, REPORTING_API, TYPED_IN, NOT_IN_API, NOT_RETURNED }

    /** Impressions and click-through rate, from the Reporting API or typed in from Studio; null fields when missing. */
    public record Reach(Long impressions, Double clickThroughRate, Source source, String note) {
        public static Reach missing(String note) {
            return new Reach(null, null, Source.NOT_RETURNED, note);
        }
    }

    private static final String STUDIO_ONLY = "YouTube Studio only: the YouTube Analytics API does not offer it.";

    public List<Map<String, Object>> rows(Map<String, Object> totals, Long lifetimeViews, Reach reach) {
        Collection<?> failed = totals.get("unavailable") instanceof Collection<?> c ? c : List.of();
        Double views = num(totals, "views"), minutes = num(totals, "estimatedMinutesWatched");
        Double gained = num(totals, "subscribersGained"), lost = num(totals, "subscribersLost");
        Double likes = num(totals, "likes"), dislikes = num(totals, "dislikes");
        List<Map<String, Object>> out = new ArrayList<>();

        out.add(row("totalViews", "Total views", "count", lifetimeViews == null ? null : lifetimeViews.doubleValue(),
                lifetimeViews == null ? Source.NOT_RETURNED : Source.DATA_API, "Lifetime public view counter; not limited to the dates chosen."));
        out.add(api("engagedViews", "Engaged views", "count", totals, failed));
        out.add(api("averageViewDuration", "Average view duration", "duration", totals, failed));
        out.add(api("averageViewPercentage", "Average percentage viewed (%)", "percent", totals, failed));
        out.add(row("stayedToWatch", "Stayed to watch (%)", "percent", null, Source.NOT_IN_API,
                "YouTube Studio only, and only for Shorts (viewed vs swiped away)."));
        out.add(row("uniqueViewers", "Unique viewers", "count", null, Source.NOT_IN_API, STUDIO_ONLY));
        out.add(row("averageViewsPerViewer", "Average views per viewer", "decimal", null, Source.NOT_IN_API,
                "Needs unique viewers, which only YouTube Studio has."));
        out.add(row("newViewers", "New viewers", "count", null, Source.NOT_IN_API, STUDIO_ONLY));
        out.add(row("returningViewers", "Returning viewers", "count", null, Source.NOT_IN_API, STUDIO_ONLY));
        out.add(row("regularViewers", "Regular viewers", "count", null, Source.NOT_IN_API, STUDIO_ONLY));
        out.add(api("subscribersGained", "Subscribers gained", "count", totals, failed));
        out.add(api("subscribersLost", "Subscribers lost", "count", totals, failed));
        out.add(api("likes", "Likes", "count", totals, failed));
        out.add(api("shares", "Shares", "count", totals, failed));
        out.add(api("comments", "Comments added", "count", totals, failed));
        out.add(likes == null || dislikes == null
                ? row("likesVsDislikes", "Likes (vs dislikes) (%)", "percent", null, Source.NOT_RETURNED, "Needs likes and dislikes.")
                : row("likesVsDislikes", "Likes (vs dislikes) (%)", "percent", likes + dislikes == 0 ? null : round(likes * 100 / (likes + dislikes), 2),
                Source.CALCULATED, "Likes ÷ (likes + dislikes)" + (likes + dislikes == 0 ? "; no likes or dislikes yet." : ".")));
        out.add(api("redViews", "YouTube Premium views", "count", totals, failed));
        Double redMinutes = num(totals, "estimatedRedMinutesWatched");
        out.add(redMinutes == null ? notReturned("premiumWatchHours", "YouTube Premium watch time (hours)", "hours", failed.contains("estimatedRedMinutesWatched"))
                : row("premiumWatchHours", "YouTube Premium watch time (hours)", "hours", round(redMinutes / 60, 4), Source.CALCULATED, "Premium minutes watched ÷ 60."));
        out.add(api("views", "Views", "count", totals, failed));
        out.add(minutes == null ? notReturned("watchHours", "Watch time (hours)", "hours", false)
                : row("watchHours", "Watch time (hours)", "hours", round(minutes / 60, 4), Source.CALCULATED, "Minutes watched ÷ 60."));
        out.add(gained == null || lost == null ? notReturned("subscribers", "Subscribers", "count", false)
                : row("subscribers", "Subscribers", "count", gained - lost, Source.CALCULATED, "Subscribers gained − subscribers lost."));
        out.add(row("impressions", "Thumbnail impressions", "count", reach.impressions() == null ? null : reach.impressions().doubleValue(),
                reach.impressions() == null && reach.source() != Source.NOT_IN_API ? Source.NOT_RETURNED : reach.source(), reach.note()));
        out.add(row("clickThroughRate", "Thumbnail click-through rate (%)", "percent",
                reach.clickThroughRate() == null ? null : round(reach.clickThroughRate() * 100, 2),
                reach.clickThroughRate() == null ? Source.NOT_RETURNED : reach.source(), reach.note()));
        // Views per minute of video and similar are left out: Studio does not show them.
        if (views == null) out.forEach(r -> { if (r.get("source") == Source.ANALYTICS_API) r.put("note", "No analytics rows for these dates."); });
        return out;
    }

    /** The report's click-through rate may be a fraction (0.0126) or a percentage (1.26); always return a fraction. */
    public static Double asFraction(Double ctr) {
        return ctr == null ? null : ctr > 1 ? ctr / 100.0 : ctr;
    }

    private Map<String, Object> api(String key, String label, String unit, Map<String, Object> totals, Collection<?> failed) {
        Double v = num(totals, key);
        if (v == null) return notReturned(key, label, unit, failed.contains(key));
        return row(key, label, unit, v, Source.ANALYTICS_API, null);
    }

    private Map<String, Object> notReturned(String key, String label, String unit, boolean refused) {
        return row(key, label, unit, null, Source.NOT_RETURNED,
                refused ? "YouTube refused this metric for your channel." : "Not returned for these dates.");
    }

    private static Map<String, Object> row(String key, String label, String unit, Double value, Source source, String note) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("key", key);
        r.put("label", label);
        r.put("unit", unit);
        r.put("value", value);
        r.put("source", source);
        r.put("note", note);
        return r;
    }

    private static Double num(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Number n) return n.doubleValue();
        try {
            return v == null ? null : Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double round(double v, int places) {
        double s = Math.pow(10, places);
        return Math.round(v * s) / s;
    }
}
