package com.youtube.analytics.service.plan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure: turns the other features' results into one short plan for the week. Every input may be
 * null (that feature failed or has no data); the plan then simply leaves that part out.
 */
public class WeeklyPlanBuilder {

    /** What was published recently. */
    public record Publishing(int longFormLast7Days, int shortsLast7Days, LocalDate lastLongForm, LocalDate lastShort) { }

    /** The video that won the most subscribers recently. */
    public record BestVideo(String videoId, String title, long subscribersGained) { }

    static final int SHORTS_PER_WEEK = 3;
    private static final Set<String> FIXABLE = Set.of("PACKAGING", "RETENTION", "REACH", "CONVERSION");
    private static final Map<String, Integer> RANK = Map.of("HIGH", 0, "MEDIUM", 1, "LOW", 2);

    @SuppressWarnings("unchecked")
    public Map<String, Object> build(Map<String, Object> milestone, Map<String, Object> checkup, Map<String, Object> shorts,
                                     Publishing publishing, BestVideo best, LocalDate today) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("growth", growth(milestone));

        List<Map<String, Object>> actions = new ArrayList<>();
        if (checkup != null && "READY".equals(checkup.get("status"))) {
            Map<String, Object> video = (Map<String, Object>) checkup.get("video");
            List<Map<String, Object>> diagnosis = (List<Map<String, Object>>) checkup.get("diagnosis");
            Map<String, Object> top = diagnosis == null || diagnosis.isEmpty() ? null : diagnosis.get(0);
            if (top != null && FIXABLE.contains(String.valueOf(top.get("area")))) {
                actions.add(action("LATEST_UPLOAD", String.valueOf(top.get("priority")), "Fix your latest upload: \"" + video.get("title") + "\"",
                        top.get("finding") + " " + top.get("action"), "#/video/checkup", (String) video.get("videoId")));
            } else if (top != null && "WORKING".equals(top.get("area"))) {
                actions.add(action("LATEST_UPLOAD", "MEDIUM", "Repeat what worked in \"" + video.get("title") + "\"",
                        top.get("finding") + " " + top.get("action"), "#/video/checkup", (String) video.get("videoId")));
            }
        }

        if (publishing != null) {
            long sinceLong = publishing.lastLongForm() == null ? Long.MAX_VALUE : ChronoUnit.DAYS.between(publishing.lastLongForm(), today);
            if (publishing.longFormLast7Days() == 0) {
                actions.add(action("PUBLISH", sinceLong >= 14 ? "HIGH" : "MEDIUM", "Publish a long-form video",
                        publishing.lastLongForm() == null ? "No recent long-form upload was found."
                                : "Your last long-form video went up " + sinceLong + " days ago. Long videos bring most of your watch time and subscribers; aim for one a week.",
                        "#/studio/planner", null));
            }
            if (publishing.shortsLast7Days() < SHORTS_PER_WEEK) {
                int missing = SHORTS_PER_WEEK - publishing.shortsLast7Days();
                actions.add(action("PUBLISH", "MEDIUM", "Post " + missing + " more Short" + (missing == 1 ? "" : "s") + " this week",
                        "You posted " + publishing.shortsLast7Days() + " in the last 7 days. Cut them from your latest long video's best moments, each linking back to it.",
                        "#/shorts/coach", null));
            }
        }

        if (shorts != null && "READY".equals(shorts.get("status"))) {
            List<Map<String, Object>> recs = (List<Map<String, Object>>) shorts.get("recommendations");
            recs.stream().filter(r -> !Set.of("CONSISTENCY", "STEADY", "MORE_DATA").contains(String.valueOf(r.get("area")))).findFirst()
                    .ifPresent(r -> actions.add(action("SHORTS", String.valueOf(r.get("priority")), "Shorts: " + sentence(String.valueOf(r.get("finding"))),
                            String.valueOf(r.get("action")), "#/shorts/coach", null)));
        }

        if (best != null && best.subscribersGained() > 0) {
            actions.add(action("FILM_NEXT", "MEDIUM", "Film a follow-up to \"" + best.title() + "\"",
                    String.format(Locale.ROOT, "It won you %,d subscribers in the last 90 days, more than any other video. Do the next part, go deeper, or answer the questions in its comments. Use the Idea finder for more.", best.subscribersGained()),
                    "#/ideas/finder", best.videoId()));
        }

        actions.sort(Comparator.comparingInt(a -> RANK.getOrDefault(String.valueOf(a.get("priority")), 3)));
        plan.put("actions", actions);
        plan.put("publishing", publishing == null ? null : Map.of("longFormLast7Days", publishing.longFormLast7Days(), "shortsLast7Days", publishing.shortsLast7Days()));
        plan.put("latestUpload", checkup == null ? null : latest(checkup));
        return plan;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> growth(Map<String, Object> milestone) {
        if (milestone == null) return null;
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("currentSubscribers", milestone.get("currentSubscribers"));
        g.put("goal", milestone.get("goal"));
        g.put("progressPercent", milestone.get("progressPercent"));
        Map<String, Object> pace = (Map<String, Object>) milestone.get("pace");
        Map<String, Object> last28 = pace == null ? null : (Map<String, Object>) pace.get("last28Days");
        g.put("netLast28Days", last28 == null ? null : last28.get("net"));
        g.put("netPerDay", last28 == null ? null : last28.get("netPerDay"));
        Map<String, Object> target = (Map<String, Object>) milestone.get("target");
        if (target != null) {
            g.put("targetDate", target.get("targetDate"));
            g.put("onTrack", target.get("onTrack"));
            g.put("requiredNetPerDay", target.get("requiredNetPerDay"));
            g.put("paceMultipleNeeded", target.get("paceMultipleNeeded"));
        }
        return g;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> latest(Map<String, Object> checkup) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("status", checkup.get("status"));
        l.put("video", checkup.get("video"));
        Map<String, Object> overall = (Map<String, Object>) checkup.get("overall");
        l.put("headline", overall == null ? checkup.get("message") : overall.get("headline"));
        l.put("verdict", overall == null ? null : overall.get("verdict"));
        Map<String, Object> window = (Map<String, Object>) checkup.get("window");
        l.put("ageDays", window == null ? null : window.get("ageDays"));
        return l;
    }

    private static Map<String, Object> action(String area, String priority, String title, String detail, String link, String videoId) {
        Map<String, Object> a = new LinkedHashMap<>();
        // Stable within a week (same area and title), so a ticked action stays ticked on reload.
        a.put("id", area.toLowerCase(Locale.ROOT) + "-" + Integer.toHexString(title.hashCode()));
        a.put("area", area);
        a.put("priority", priority);
        a.put("title", title);
        a.put("detail", detail);
        a.put("link", link);
        a.put("videoId", videoId);
        return a;
    }

    /** "Your most-viewed Short, …" → the first sentence, without its full stop, for a title line. */
    private static String sentence(String text) {
        int end = text.indexOf(". ");
        String first = end > 0 ? text.substring(0, end) : text;
        return first.endsWith(".") ? first.substring(0, first.length() - 1) : first;
    }
}
