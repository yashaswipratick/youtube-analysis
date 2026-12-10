package com.youtube.analytics.service.checkup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Pure comparison of one upload against the creator's other uploads at the same age
 * (same number of days since publishing, same format), and a diagnosis of where it is
 * losing: packaging (click rate), retention, reach (impressions) or subscriber conversion.
 */
public class UploadCheckupCalculator {

    /** One video's totals over its first {@code ageDays} days. Reach fields are null when the report is not ready. */
    public record VideoStats(String videoId, String title, long views, double watchMinutes, double averageViewPercentage,
                             double averageViewDurationSeconds, long subscribersGained, long likes, long comments, long shares,
                             Long impressions, Double clickThroughRate) {

        double subscribersPer1000Views() { return views == 0 ? 0 : subscribersGained * 1000.0 / views; }

        double engagementPer1000Views() { return views == 0 ? 0 : (likes + comments + shares) * 1000.0 / views; }
    }

    static final int MIN_PEERS = 3;

    public Map<String, Object> compare(VideoStats target, List<VideoStats> peers, int ageDays) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ageDays", ageDays);
        result.put("peersCompared", peers.size());
        boolean comparable = peers.size() >= MIN_PEERS;
        result.put("comparable", comparable);

        List<Map<String, Object>> metrics = new ArrayList<>();
        metrics.add(metric("views", "Views", target, peers, s -> (double) s.views(), 0.8, 1.2));
        metrics.add(metric("impressions", "Impressions", target, peers, s -> s.impressions() == null ? null : s.impressions().doubleValue(), 0.8, 1.2));
        metrics.add(metric("clickThroughRate", "Impressions click-through rate", target, peers, VideoStats::clickThroughRate, 0.9, 1.1));
        metrics.add(metric("averageViewPercentage", "Average percentage viewed", target, peers, VideoStats::averageViewPercentage, 0.9, 1.1));
        metrics.add(metric("averageViewDuration", "Average view duration (seconds)", target, peers, VideoStats::averageViewDurationSeconds, 0.85, 1.15));
        metrics.add(metric("subscribersPer1000Views", "Subscribers per 1,000 views", target, peers, VideoStats::subscribersPer1000Views, 0.8, 1.2));
        metrics.add(metric("engagementPer1000Views", "Likes, comments and shares per 1,000 views", target, peers, VideoStats::engagementPer1000Views, 0.8, 1.2));
        metrics.add(metric("watchMinutes", "Watch time (minutes)", target, peers, VideoStats::watchMinutes, 0.8, 1.2));
        result.put("metrics", metrics);

        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        metrics.forEach(m -> byKey.put((String) m.get("key"), m));
        result.put("overall", comparable ? overall(byKey.get("views")) : null);
        result.put("areas", comparable ? areas(byKey) : List.of());
        result.put("diagnosis", comparable ? diagnosis(byKey) : List.of(Map.of(
                "area", "NOT_ENOUGH_HISTORY", "priority", "LOW",
                "finding", "Fewer than " + MIN_PEERS + " of your earlier uploads in this format are old enough to compare at day " + ageDays + ".",
                "action", "Check again in a few days, or compare against a longer history once you have more uploads.")));
        result.put("peers", peers.stream()
                .sorted(Comparator.comparingLong(VideoStats::views).reversed())
                .map(p -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("videoId", p.videoId());
                    row.put("title", p.title());
                    row.put("views", p.views());
                    row.put("averageViewPercentage", round(p.averageViewPercentage(), 1));
                    row.put("subscribersGained", p.subscribersGained());
                    row.put("clickThroughRate", p.clickThroughRate());
                    return row;
                }).toList());
        return result;
    }

    // ---- per-metric comparison --------------------------------------------------------------

    private Map<String, Object> metric(String key, String label, VideoStats target, List<VideoStats> peers,
                                       Function<VideoStats, Double> value, double weakBelow, double strongAbove) {
        Double mine = value.apply(target);
        List<Double> others = peers.stream().map(value).filter(Objects::nonNull).sorted().toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("value", mine == null ? null : round(mine, 4));
        Double median = others.size() >= MIN_PEERS ? median(others) : null;
        m.put("yourMedian", median == null ? null : round(median, 4));
        Double ratio = mine == null || median == null || median == 0 ? null : mine / median;
        m.put("ratio", ratio == null ? null : round(ratio, 2));
        if (mine != null && others.size() >= MIN_PEERS) {
            long better = others.stream().filter(o -> o > mine).count();
            m.put("rank", better + 1);
            m.put("rankOf", others.size() + 1);
        }
        m.put("verdict", ratio == null ? null : ratio <= weakBelow ? "WEAK" : ratio >= strongAbove ? "STRONG" : "TYPICAL");
        return m;
    }

    private Map<String, Object> overall(Map<String, Object> views) {
        Map<String, Object> o = new LinkedHashMap<>();
        Object verdict = views.get("verdict");
        o.put("verdict", verdict);
        o.put("ratio", views.get("ratio"));
        o.put("rank", views.get("rank"));
        o.put("rankOf", views.get("rankOf"));
        String headline;
        if (verdict == null) headline = "Not enough data to compare views yet.";
        else if ("STRONG".equals(verdict)) headline = "Ahead of your typical upload at this age.";
        else if ("WEAK".equals(verdict)) headline = "Behind your typical upload at this age.";
        else headline = "In line with your typical upload at this age.";
        o.put("headline", headline);
        return o;
    }

    private List<Map<String, Object>> areas(Map<String, Map<String, Object>> m) {
        List<Map<String, Object>> areas = new ArrayList<>();
        areas.add(area("PACKAGING", "Packaging: do people click?", m.get("clickThroughRate")));
        areas.add(area("RETENTION", "Retention: do they keep watching?", m.get("averageViewPercentage")));
        areas.add(area("REACH", "Reach: does YouTube show it?", m.get("impressions")));
        areas.add(area("CONVERSION", "Conversion: do viewers subscribe?", m.get("subscribersPer1000Views")));
        return areas;
    }

    private Map<String, Object> area(String key, String label, Map<String, Object> metric) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("area", key);
        a.put("label", label);
        a.put("metric", metric.get("key"));
        a.put("verdict", metric.get("verdict"));
        a.put("ratio", metric.get("ratio"));
        return a;
    }

    // ---- diagnosis --------------------------------------------------------------------------

    private List<Map<String, Object>> diagnosis(Map<String, Map<String, Object>> m) {
        String ctr = verdict(m, "clickThroughRate"), avp = verdict(m, "averageViewPercentage"),
                reach = verdict(m, "impressions"), subs = verdict(m, "subscribersPer1000Views"), views = verdict(m, "views");
        List<Map<String, Object>> out = new ArrayList<>();
        if ("WEAK".equals(ctr)) {
            out.add(finding("PACKAGING", "HIGH",
                    "Fewer people who saw it clicked: " + pct(m.get("clickThroughRate"), "value") + " click-through rate against your usual " + pct(m.get("clickThroughRate"), "yourMedian") + ".",
                    "Test a new title or thumbnail now (YouTube Studio's Test & Compare runs both for you). Make the thumbnail show the single most surprising moment, and the title promise it."));
        }
        if ("WEAK".equals(avp)) {
            out.add(finding("RETENTION", "HIGH",
                    "People who clicked left earlier than usual: " + num(m.get("averageViewPercentage"), "value") + "% viewed on average against your usual " + num(m.get("averageViewPercentage"), "yourMedian") + "%.",
                    "Open this video in Speaking Coach to see the moment viewers leave, and check that the first 30 seconds deliver what the title and thumbnail promised."));
        }
        if ("WEAK".equals(reach)) {
            boolean contentWorks = !"WEAK".equals(ctr) && !"WEAK".equals(avp);
            out.add(finding("REACH", contentWorks ? "MEDIUM" : "LOW",
                    "YouTube showed it to fewer people than usual: " + num(m.get("impressions"), "value") + " impressions against your usual " + num(m.get("impressions"), "yourMedian") + ".",
                    contentWorks
                            ? "Clicks and retention are fine, so give it a push: add it to end screens and a pinned comment on your related videos, post it to the Community tab, and share it where your viewers are."
                            : "Reach usually follows clicks and retention; fix those first."));
        }
        if ("WEAK".equals(subs)) {
            out.add(finding("CONVERSION", "MEDIUM",
                    "Viewers subscribed less than usual: " + num(m.get("subscribersPer1000Views"), "value") + " per 1,000 views against your usual " + num(m.get("subscribersPer1000Views"), "yourMedian") + ".",
                    "Give a reason to subscribe that matches this video: say what is coming next in the series or trip, right after a high point, not at the start."));
        }
        if (out.isEmpty()) {
            if ("STRONG".equals(views) || "STRONG".equals(avp) || "STRONG".equals(ctr)) {
                out.add(finding("WORKING", "LOW", "This upload is doing better than your usual on " + strengths(m) + ".",
                        "Note what was different (topic, title style, thumbnail, opening) and use it in your next video. A follow-up on the same topic is worth considering."));
            } else {
                out.add(finding("TYPICAL", "LOW", "Nothing stands out: clicks, retention and subscribers are close to your usual.",
                        "To grow faster than usual, change one thing in the next upload, such as a stronger thumbnail or a shorter opening, and compare the check-up afterwards."));
            }
        }
        return out;
    }

    private String strengths(Map<String, Map<String, Object>> m) {
        List<String> s = new ArrayList<>();
        if ("STRONG".equals(verdict(m, "views"))) s.add("views");
        if ("STRONG".equals(verdict(m, "clickThroughRate"))) s.add("click-through rate");
        if ("STRONG".equals(verdict(m, "averageViewPercentage"))) s.add("retention");
        if ("STRONG".equals(verdict(m, "subscribersPer1000Views"))) s.add("subscribers per view");
        return s.isEmpty() ? "some measures" : String.join(", ", s);
    }

    private static String verdict(Map<String, Map<String, Object>> m, String key) {
        return (String) m.get(key).get("verdict");
    }

    private static Map<String, Object> finding(String area, String priority, String finding, String action) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("area", area);
        f.put("priority", priority);
        f.put("finding", finding);
        f.put("action", action);
        return f;
    }

    /** CTR arrives as a fraction (0.052) from the Reporting API; show it as a percentage. */
    private static String pct(Map<String, Object> metric, String field) {
        Object v = metric.get(field);
        if (!(v instanceof Number n)) return "—";
        double value = n.doubleValue() <= 1 ? n.doubleValue() * 100 : n.doubleValue();
        return String.format(java.util.Locale.ROOT, "%.1f%%", value);
    }

    private static String num(Map<String, Object> metric, String field) {
        Object v = metric.get(field);
        if (!(v instanceof Number n)) return "—";
        double d = n.doubleValue();
        return d >= 100 ? String.format(java.util.Locale.ROOT, "%,.0f", d) : String.format(java.util.Locale.ROOT, "%.1f", d);
    }

    static double median(List<Double> sorted) {
        int n = sorted.size();
        return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
    }

    private static double round(double value, int places) {
        double scale = Math.pow(10, places);
        return Math.round(value * scale) / scale;
    }
}
