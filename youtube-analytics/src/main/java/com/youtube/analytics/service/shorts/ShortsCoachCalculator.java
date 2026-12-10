package com.youtube.analytics.service.shorts;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Pure analysis of a channel's Shorts: which ones turn viewers into subscribers (not just
 * which got views), which lengths work, how often viewers watch to the end or loop, and
 * which Shorts lose viewers early.
 */
public class ShortsCoachCalculator {

    /** One Short's totals from publishing to the data cut-off. */
    public record ShortStats(String videoId, String title, LocalDate publishedOn, long durationSeconds, long views,
                             double averageViewPercentage, double averageViewDurationSeconds, long subscribersGained,
                             long likes, long comments, long shares) {

        double subscribersPer1000Views() { return views == 0 ? 0 : subscribersGained * 1000.0 / views; }

        double engagementPer1000Views() { return views == 0 ? 0 : (likes + comments + shares) * 1000.0 / views; }
    }

    /** Shorts with fewer views than this are listed but left out of rankings and medians: their rates are noise. */
    static final long MIN_VIEWS = 100;
    static final int MIN_BUCKET = 3;
    private static final int[][] LENGTH_BUCKETS = {{0, 15}, {16, 30}, {31, 45}, {46, 60}, {61, 90}, {91, 180}};

    public Map<String, Object> analyze(List<ShortStats> shorts, LocalDate dataEnd) {
        List<ShortStats> counted = shorts.stream().filter(s -> s.views() >= MIN_VIEWS).toList();
        Map<String, Object> r = new LinkedHashMap<>();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("shorts", shorts.size());
        summary.put("shortsRanked", counted.size());
        summary.put("views", shorts.stream().mapToLong(ShortStats::views).sum());
        summary.put("subscribersGained", shorts.stream().mapToLong(ShortStats::subscribersGained).sum());
        summary.put("medianViews", medianOf(counted, s -> s.views()));
        summary.put("medianAverageViewPercentage", medianOf(counted, ShortStats::averageViewPercentage));
        summary.put("medianSubscribersPer1000Views", medianOf(counted, ShortStats::subscribersPer1000Views));
        long looping = counted.stream().filter(s -> s.averageViewPercentage() >= 100).count();
        summary.put("loopingPercent", counted.isEmpty() ? null : round(looping * 100.0 / counted.size(), 0));
        r.put("summary", summary);

        r.put("shorts", shorts.stream().map(s -> row(s, dataEnd)).toList());
        r.put("bestConverters", counted.stream().sorted(Comparator.comparingDouble(ShortStats::subscribersPer1000Views).reversed()
                .thenComparing(Comparator.comparingLong(ShortStats::views).reversed())).limit(5).map(s -> row(s, dataEnd)).toList());
        r.put("mostViewed", counted.stream().sorted(Comparator.comparingLong(ShortStats::views).reversed()).limit(5).map(s -> row(s, dataEnd)).toList());
        r.put("earlySwipes", counted.stream().sorted(Comparator.comparingDouble(ShortStats::averageViewPercentage)).limit(3).map(s -> row(s, dataEnd)).toList());
        List<Map<String, Object>> buckets = lengthBuckets(counted);
        r.put("lengths", buckets);
        r.put("cadence", cadence(shorts, dataEnd));
        r.put("recommendations", recommendations(summary, counted, buckets, cadence(shorts, dataEnd)));
        return r;
    }

    // ---- pieces -------------------------------------------------------------------------------

    private Map<String, Object> row(ShortStats s, LocalDate dataEnd) {
        long age = Math.max(1, ChronoUnit.DAYS.between(s.publishedOn(), dataEnd) + 1);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("videoId", s.videoId());
        row.put("title", s.title());
        row.put("publishedOn", s.publishedOn().toString());
        row.put("durationSeconds", s.durationSeconds());
        row.put("views", s.views());
        row.put("viewsPerDay", round(s.views() / (double) age, 1));
        row.put("averageViewPercentage", round(s.averageViewPercentage(), 1));
        row.put("subscribersGained", s.subscribersGained());
        row.put("subscribersPer1000Views", round(s.subscribersPer1000Views(), 2));
        row.put("engagementPer1000Views", round(s.engagementPer1000Views(), 1));
        row.put("loops", s.averageViewPercentage() >= 100);
        row.put("ranked", s.views() >= MIN_VIEWS);
        return row;
    }

    private List<Map<String, Object>> lengthBuckets(List<ShortStats> counted) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int[] b : LENGTH_BUCKETS) {
            List<ShortStats> in = counted.stream().filter(s -> s.durationSeconds() >= b[0] && s.durationSeconds() <= b[1]).toList();
            if (in.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", b[0] == 0 ? "Up to " + b[1] + "s" : b[0] + "–" + b[1] + "s");
            m.put("fromSeconds", b[0]);
            m.put("toSeconds", b[1]);
            m.put("shorts", in.size());
            m.put("medianViews", medianOf(in, s -> s.views()));
            m.put("medianAverageViewPercentage", medianOf(in, ShortStats::averageViewPercentage));
            m.put("medianSubscribersPer1000Views", medianOf(in, ShortStats::subscribersPer1000Views));
            out.add(m);
        }
        out.stream().filter(m -> (int) m.get("shorts") >= MIN_BUCKET)
                .max(Comparator.comparingDouble(m -> (Double) m.get("medianViews")))
                .ifPresent(m -> m.put("best", true));
        return out;
    }

    /** Shorts published in each of the last 8 weeks, oldest first. */
    private List<Map<String, Object>> cadence(List<ShortStats> shorts, LocalDate dataEnd) {
        List<Map<String, Object>> weeks = new ArrayList<>();
        for (int w = 7; w >= 0; w--) {
            LocalDate end = dataEnd.minusDays(7L * w), start = end.minusDays(6);
            long count = shorts.stream().filter(s -> !s.publishedOn().isBefore(start) && !s.publishedOn().isAfter(end)).count();
            weeks.add(Map.of("weekStart", start.toString(), "weekEnd", end.toString(), "shorts", count));
        }
        return weeks;
    }

    private List<Map<String, Object>> recommendations(Map<String, Object> summary, List<ShortStats> counted,
                                                      List<Map<String, Object>> buckets, List<Map<String, Object>> cadence) {
        List<Map<String, Object>> recs = new ArrayList<>();
        if (counted.size() < MIN_BUCKET) {
            recs.add(rec("MORE_DATA", "LOW", "Fewer than " + MIN_BUCKET + " of your Shorts have " + MIN_VIEWS + "+ views, so patterns are not reliable yet.",
                    "Post Shorts regularly for a few weeks; this page gets more useful with every one."));
            return recs;
        }
        Double medianConv = (Double) summary.get("medianSubscribersPer1000Views");
        ShortStats bestConv = counted.stream().max(Comparator.comparingDouble(ShortStats::subscribersPer1000Views)).orElseThrow();
        if (medianConv != null && bestConv.subscribersPer1000Views() > 0 && bestConv.subscribersPer1000Views() >= medianConv * 2) {
            recs.add(rec("CONVERSION", "HIGH",
                    String.format(Locale.ROOT, "\"%s\" brought %.1f subscribers per 1,000 views, %s your Shorts median.", bestConv.title(),
                            bestConv.subscribersPer1000Views(), medianConv == 0 ? "far above" : String.format(Locale.ROOT, "%.1f×", bestConv.subscribersPer1000Views() / medianConv)),
                    "Make more Shorts like this one: same kind of moment, same promise. Subscribers, not views, are what move you toward 1M."));
        }
        ShortStats topViews = counted.stream().max(Comparator.comparingLong(ShortStats::views)).orElseThrow();
        if (medianConv != null && topViews != bestConv && topViews.subscribersPer1000Views() < medianConv * 0.6) {
            recs.add(rec("VIEWS_WITHOUT_SUBSCRIBERS", "MEDIUM",
                    String.format(Locale.ROOT, "Your most-viewed Short, \"%s\", converted only %.1f subscribers per 1,000 views.", topViews.title(), topViews.subscribersPer1000Views()),
                    "Viral topics outside your niche bring views but not subscribers. Tie Shorts to what your channel is about (your trips, your life as a creator) and end with a reason to see more."));
        }
        Double medianAvp = (Double) summary.get("medianAverageViewPercentage");
        if (medianAvp != null && medianAvp < 70) {
            recs.add(rec("HOOK", "HIGH", String.format(Locale.ROOT, "On a typical Short, viewers watch %.0f%% of it: most swipe away before the end.", medianAvp),
                    "Open on the most interesting frame with no intro, put the payoff in the first 2 seconds as text, and cut every pause. Rework the Shorts listed under \"Where viewers swipe away\"."));
        } else if (medianAvp != null && medianAvp >= 100) {
            recs.add(rec("LOOPS", "LOW", String.format(Locale.ROOT, "Viewers watch %.0f%% of a typical Short, so many rewatch or loop.", medianAvp),
                    "Keep making endings that flow back into the start; loops tell YouTube the Short is worth showing to more people."));
        }
        buckets.stream().filter(b -> Boolean.TRUE.equals(b.get("best"))).findFirst().ifPresent(best -> {
            long shareInBest = counted.stream().filter(s -> s.durationSeconds() >= (int) best.get("fromSeconds") && s.durationSeconds() <= (int) best.get("toSeconds")).count();
            if (shareInBest * 2 < counted.size()) {
                recs.add(rec("LENGTH", "MEDIUM", String.format(Locale.ROOT, "Your %s Shorts get the most views (median %,.0f), but only %d of %d are that length.",
                                best.get("label"), (Double) best.get("medianViews"), shareInBest, counted.size()),
                        "Cut more of your Shorts to " + best.get("label") + ". Compare again after a few weeks."));
            }
        });
        long recentWeeks = cadence.subList(4, 8).stream().filter(w -> ((Number) w.get("shorts")).longValue() > 0).count();
        if (recentWeeks < 3) {
            recs.add(rec("CONSISTENCY", "MEDIUM", "You posted Shorts in " + recentWeeks + " of the last 4 weeks.",
                    "Pick a rhythm you can keep, such as 3 Shorts a week cut from each long video, and stick to it."));
        }
        if (recs.isEmpty()) recs.add(rec("STEADY", "LOW", "No single weak spot stands out across your Shorts.",
                "Keep testing one change at a time (hook text, length, topic) and watch subscribers per 1,000 views."));
        return recs;
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Map<String, Object> rec(String area, String priority, String finding, String action) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("area", area);
        m.put("priority", priority);
        m.put("finding", finding);
        m.put("action", action);
        return m;
    }

    private static Double medianOf(List<ShortStats> list, ToDoubleFunction<ShortStats> f) {
        if (list.isEmpty()) return null;
        List<Double> v = list.stream().map(s -> f.applyAsDouble(s)).sorted().toList();
        int n = v.size();
        double m = n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2;
        return round(m, 2);
    }

    private static double round(double value, int places) {
        double scale = Math.pow(10, places);
        return Math.round(value * scale) / scale;
    }
}
