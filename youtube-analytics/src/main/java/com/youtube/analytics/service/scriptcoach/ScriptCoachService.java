package com.youtube.analytics.service.scriptcoach;

import com.youtube.analytics.service.progress.ProgressStore;
import com.youtube.analytics.service.scriptcoach.ScriptCoachCalculator.SpeakingProfile;
import com.youtube.analytics.service.vlogscript.VlogScriptStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Connects the Idea finder and Speaking Coach history to the VlogScript Studio script library. */
@Slf4j
@Service
public class ScriptCoachService {

    /** Ideas sent to the Studio go into one trip, which the Studio shows like any other. */
    public static final String IDEAS_TRIP_ID = "idea-drafts";
    private static final String IDEAS_TRIP_NAME = "Idea drafts";

    private final VlogScriptStore scripts;
    private final ProgressStore progress;
    private final ScriptCoachCalculator calculator = new ScriptCoachCalculator();

    public ScriptCoachService(VlogScriptStore scripts, ProgressStore progress) {
        this.scripts = scripts;
        this.progress = progress;
    }

    /** Adds the idea as a new episode in the "Idea drafts" trip and returns where it went. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> draftFromIdea(String ownerId, String idea, String topic, String evidence) {
        if (idea == null || idea.isBlank()) throw new IllegalArgumentException("An idea is required.");
        if (idea.length() > 300) throw new IllegalArgumentException("The idea is too long (300 characters at most).");
        Map<String, Object> episode = calculator.draftEpisode(idea, topic, evidence, profile(ownerId));
        Map<String, Object> trip = scripts.getTrip(ownerId, IDEAS_TRIP_ID).<Map<String, Object>>map(LinkedHashMap::new).orElseGet(() -> {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", IDEAS_TRIP_ID);
            t.put("name", IDEAS_TRIP_NAME);
            t.put("tripLabel", "From the Idea finder");
            t.put("tripType", "Ideas");
            t.put("episodes", List.of());
            return t;
        });
        List<Map<String, Object>> episodes = new ArrayList<>((List<Map<String, Object>>) trip.getOrDefault("episodes", List.of()));
        episodes.add(episode);
        trip.put("episodes", episodes);
        // The Studio keeps whichever copy is newer, so mark this one as the latest edit.
        trip.put("clientUpdatedAt", Instant.now().toString());
        scripts.saveTrip(ownerId, trip);
        return Map.of("tripId", IDEAS_TRIP_ID, "tripName", Objects.toString(trip.get("name"), IDEAS_TRIP_NAME),
                "episodeId", episode.get("id"), "title", episode.get("title"));
    }

    /** Trips and episodes, for the Script check picker. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> episodes(String ownerId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> trip : scripts.listTrips(ownerId)) {
            for (Map<String, Object> ep : (List<Map<String, Object>>) trip.getOrDefault("episodes", List.of())) {
                List<Map<String, Object>> sections = (List<Map<String, Object>>) ep.getOrDefault("sections", List.of());
                int words = sections.stream().mapToInt(s -> ScriptCoachCalculator.countWords(Objects.toString(s.get("script"), ""))).sum();
                out.add(Map.of("tripId", trip.get("id"), "tripName", Objects.toString(trip.get("name"), ""),
                        "episodeId", ep.get("id"), "title", Objects.toString(ep.get("title"), "Episode"), "words", words));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> check(String ownerId, String tripId, String episodeId) {
        Map<String, Object> trip = scripts.getTrip(ownerId, tripId)
                .orElseThrow(() -> new IllegalArgumentException("Trip not found. Sync VlogScript Studio first."));
        Map<String, Object> episode = ((List<Map<String, Object>>) trip.getOrDefault("episodes", List.of())).stream()
                .filter(e -> Objects.equals(e.get("id"), episodeId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Episode not found in this trip."));
        SpeakingProfile profile = profile(ownerId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("episode", Map.of("tripId", tripId, "tripName", Objects.toString(trip.get("name"), ""),
                "episodeId", episodeId, "title", Objects.toString(episode.get("title"), "Episode")));
        result.putAll(calculator.check((List<Map<String, Object>>) episode.getOrDefault("sections", List.of()), profile));
        result.put("speaking", profile.wordsPerMinute() == null ? null : Map.of("wordsPerMinute", profile.wordsPerMinute(),
                "focusArea", Objects.toString(profile.focusArea(), ""), "focus", Objects.toString(profile.focus(), "")));
        result.put("notes", List.of(profile.wordsPerMinute() == null
                ? "Timings assume 150 words per minute. Analyze a few of your videos in Speaking Coach to use your own pace."
                : "Timings use your own pace from your last Speaking Coach runs.",
                "Reads the copy saved in Cassandra; press Sync in VlogScript Studio after editing."));
        return result;
    }

    private SpeakingProfile profile(String ownerId) {
        try {
            return calculator.profile(progress.list(ownerId, ProgressStore.Kind.SPEAKING));
        } catch (RuntimeException e) {
            log.warn("Could not read speaking history for the script coach: {}", e.getMessage());
            return SpeakingProfile.none();
        }
    }
}
