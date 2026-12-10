package com.youtube.analytics.service.progress;

import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubePublicApiService;
import com.youtube.analytics.service.progress.ProgressCalculator.Better;
import com.youtube.analytics.service.progress.ProgressStore.Kind;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Keeps the creator's progress history: a snapshot after each Speaking Coach run, check-up
 * and weekly plan, plus ticked-off weekly actions, and turns it into trends.
 * Recording never fails the page that triggered it; problems are logged and skipped.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProgressService {

    private final ProgressStore store;
    private final YouTubePublicApiService publicApiService;
    private final ProgressCalculator calculator = new ProgressCalculator();

    // ---- recording ---------------------------------------------------------------------------

    public void recordSpeaking(String ownerId, Map<String, Object> result) {
        if (ownerId == null) return;
        try {
            Object id = result.get("video") instanceof Map<?, ?> v ? v.get("videoId") : null;
            if (id == null) return;
            String published = null;
            try {
                String date = publicApiService.getVideoPublishDate(String.valueOf(id));
                published = date == null || date.length() < 10 ? null : date.substring(0, 10);
            } catch (RuntimeException ex) {
                log.debug("No publish date for {}: {}", id, ex.getMessage());
            }
            store.save(ownerId, Kind.SPEAKING, String.valueOf(id), calculator.speakingSnapshot(result, published, today().toString()));
        } catch (RuntimeException ex) {
            log.warn("Could not record Speaking Coach progress: {}", ex.getMessage());
        }
    }

    public void recordCheckup(String ownerId, Map<String, Object> result) {
        if (ownerId == null || !"READY".equals(result.get("status"))) return;
        try {
            Map<String, Object> snapshot = calculator.checkupSnapshot(result);
            String id = String.valueOf(snapshot.get("videoId"));
            Map<String, Object> stored = store.get(ownerId, Kind.CHECKUP, id).orElse(null);
            if (calculator.replacesCheckup(stored, snapshot)) store.save(ownerId, Kind.CHECKUP, id, snapshot);
        } catch (RuntimeException ex) {
            log.warn("Could not record check-up progress: {}", ex.getMessage());
        }
    }

    /**
     * Records this week's plan, keeping actions seen earlier in the week so ticks are not lost
     * when the data changes, and returns the IDs of actions already ticked off.
     */
    @SuppressWarnings("unchecked")
    public Set<String> recordWeek(String ownerId, Map<String, Object> plan) {
        if (ownerId == null) return Set.of();
        String week = weekOf(today()).toString();
        try {
            Map<String, Object> stored = store.get(ownerId, Kind.WEEK, week).orElse(Map.of());
            Map<String, Map<String, Object>> actions = new LinkedHashMap<>();
            for (Object o : (List<Object>) stored.getOrDefault("actions", List.of())) {
                Map<String, Object> a = (Map<String, Object>) o;
                actions.put(String.valueOf(a.get("id")), a);
            }
            for (Map<String, Object> a : (List<Map<String, Object>>) plan.getOrDefault("actions", List.of())) {
                Map<String, Object> kept = new LinkedHashMap<>();
                for (String k : List.of("id", "title", "area", "priority")) kept.put(k, a.get(k));
                actions.put(String.valueOf(a.get("id")), kept);
            }
            Map<String, Object> growth = plan.get("growth") instanceof Map<?, ?> g ? (Map<String, Object>) g : Map.of();
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("weekOf", week);
            snapshot.put("subscribers", growth.get("currentSubscribers"));
            snapshot.put("netLast28Days", growth.get("netLast28Days"));
            snapshot.put("actions", new ArrayList<>(actions.values()));
            store.save(ownerId, Kind.WEEK, week, snapshot);
            return doneIds(ownerId, week);
        } catch (RuntimeException ex) {
            log.warn("Could not record weekly plan: {}", ex.getMessage());
            return Set.of();
        }
    }

    public Map<String, Object> setActionDone(String ownerId, String actionId, boolean done) {
        if (actionId == null || actionId.isBlank() || actionId.length() > 120) throw new IllegalArgumentException("actionId is required");
        String week = weekOf(today()).toString();
        Set<String> ids = new LinkedHashSet<>(doneIds(ownerId, week));
        if (done) ids.add(actionId); else ids.remove(actionId);
        store.save(ownerId, Kind.WEEK_ACTIONS, week, Map.of("doneIds", new ArrayList<>(ids)));
        return Map.of("weekOf", week, "doneIds", ids);
    }

    @SuppressWarnings("unchecked")
    private Set<String> doneIds(String ownerId, String week) {
        Object ids = store.get(ownerId, Kind.WEEK_ACTIONS, week).orElse(Map.of()).get("doneIds");
        return ids instanceof List<?> list ? new LinkedHashSet<>((List<String>) list) : new LinkedHashSet<>();
    }

    // ---- reading -----------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    public Map<String, Object> progress(String ownerId) {
        Map<String, Object> result = new LinkedHashMap<>();

        List<Map<String, Object>> speaking = store.list(ownerId, Kind.SPEAKING);
        speaking.forEach(s -> s.putIfAbsent("publishedOn", null));
        speaking.forEach(s -> { if (s.get("publishedOn") == null) s.put("publishedOn", s.get("analyzedOn")); });
        speaking = calculator.oldestFirst(speaking, "publishedOn");
        result.put("speaking", Map.of("videos", speaking, "trends", List.of(
                calculator.trend("fillersPerMinute", "Filler words per minute", speaking, Better.LOWER, 0, 0),
                calculator.trend("retentionAt30sPercent", "Still watching at 0:30", speaking, Better.HIGHER, 0, 0),
                calculator.trend("openingBiggestDropPoints", "Biggest drop in the first 2 minutes", speaking, Better.LOWER, 0, 0),
                calculator.trend("wordsPerMinute", "Words per minute (130–160 is comfortable)", speaking, Better.BAND, 130, 160),
                calculator.trend("firstWordAtSeconds", "First spoken word (seconds)", speaking, Better.LOWER, 0, 0))));

        List<Map<String, Object>> checkups = calculator.oldestFirst(store.list(ownerId, Kind.CHECKUP), "publishedOn");
        List<Map<String, Object>> longForm = checkups.stream().filter(c -> !"SHORT".equals(c.get("format"))).toList();
        result.put("uploads", Map.of("videos", checkups, "trends", List.of(
                calculator.trend("averageViewPercentage", "Average % viewed", longForm, Better.HIGHER, 0, 0),
                calculator.trend("clickThroughRate", "Click-through rate", longForm, Better.HIGHER, 0, 0),
                calculator.trend("subscribersPer1000Views", "Subscribers per 1,000 views", longForm, Better.HIGHER, 0, 0),
                calculator.trend("viewsRatio", "Views against your usual at the same age", longForm, Better.HIGHER, 0, 0))));

        Map<String, Set<String>> done = new LinkedHashMap<>();
        store.list(ownerId, Kind.WEEK_ACTIONS).forEach(w -> done.put(String.valueOf(w.get("subjectId")),
                w.get("doneIds") instanceof List<?> l ? new LinkedHashSet<>((List<String>) l) : Set.of()));
        List<Map<String, Object>> weeks = new ArrayList<>();
        for (Map<String, Object> w : calculator.oldestFirst(store.list(ownerId, Kind.WEEK), "weekOf")) {
            List<Map<String, Object>> actions = (List<Map<String, Object>>) w.getOrDefault("actions", List.of());
            Set<String> ticked = done.getOrDefault(String.valueOf(w.get("weekOf")), Set.of());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("weekOf", w.get("weekOf"));
            row.put("subscribers", w.get("subscribers"));
            row.put("netLast28Days", w.get("netLast28Days"));
            row.put("actions", actions.size());
            row.put("actionsDone", actions.stream().filter(a -> ticked.contains(Objects.toString(a.get("id")))).count());
            weeks.add(row);
        }
        result.put("weeks", weeks);
        result.put("notes", List.of(
                "History builds up as you use the app: each Speaking Coach run, upload check-up and visit to This week saves a small snapshot.",
                "Trends compare your latest " + ProgressCalculator.RECENT + " videos with the ones before them, and need at least " + ProgressCalculator.MIN_POINTS + "."));
        return result;
    }

    public void deleteAll(String ownerId) {
        store.deleteAllForOwner(ownerId);
    }

    static LocalDate weekOf(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private static LocalDate today() {
        return LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE);
    }
}
