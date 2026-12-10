package com.youtube.analytics.service.ideas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.youtube.analytics.model.VideoMeta;
import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeDataService;
import com.youtube.analytics.service.YouTubePublicApiService;
import com.youtube.analytics.service.YouTubeStudioReportsService;
import com.youtube.analytics.service.ideas.IdeaScorer.Candidate;
import com.youtube.analytics.service.ideas.IdeaScorer.OwnWinner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Idea finder: recent outlier videos on a topic, what the creator has not covered yet,
 * title patterns that work in the niche, search suggestions, and follow-ups to the
 * creator's own subscriber-winning videos.
 *
 * <p>Each run costs about 104 YouTube Data API quota units (one search is 100) out of the
 * default 10,000 per day.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdeaFinderService {

    private static final String DATA_API = "https://www.googleapis.com/youtube/v3";
    private static final int SEARCH_RESULTS = 25;
    private static final int MAX_OWN_VIDEOS = 500;
    private static final long SHORTS_MAX_SECONDS = 180;

    private final WebClient youTubeWebClient;
    private final ObjectMapper objectMapper;
    private final YouTubeDataService youTubeDataService;
    private final YouTubePublicApiService publicApiService;
    private final YouTubeStudioReportsService studioReportsService;
    private final IdeaScorer scorer = new IdeaScorer();

    public Map<String, Object> findIdeas(String topic, String format) {
        if (topic == null || topic.trim().length() < 2) throw new IllegalArgumentException("topic must contain at least 2 characters");
        String cleanTopic = topic.trim();
        String resolvedFormat = format == null || format.isBlank() ? "all" : format.trim().toLowerCase();
        if (!Set.of("all", "shorts", "long-form").contains(resolvedFormat)) {
            throw new IllegalArgumentException("format must be all, shorts or long-form");
        }
        LocalDate today = LocalDate.now(AnalyticsDateRangeResolver.REPORTING_ZONE);
        Set<String> topicWords = scorer.keywords(cleanTopic);
        List<String> notes = new ArrayList<>();

        String myChannelId = String.valueOf(youTubeDataService.getMyChannelSummary().get("channelId"));
        List<Candidate> candidates = searchCandidates(cleanTopic, resolvedFormat, today, myChannelId);
        List<String> ownTitles = ownTitles(notes);
        List<OwnWinner> winners = ownWinners(today, notes);
        List<String> suggestions = suggestions(cleanTopic, notes);

        List<Map<String, Object>> outliers = scorer.outliers(candidates, today, ownTitles, topicWords);
        List<String> winnerTitles = outliers.stream().filter(o -> Boolean.TRUE.equals(o.get("outlier")))
                .map(o -> String.valueOf(o.get("title"))).toList();
        if (winnerTitles.size() < 3) {
            // Too few outliers to compare patterns; use the most-viewed results instead.
            winnerTitles = candidates.stream().sorted((a, b) -> Long.compare(b.views(), a.views()))
                    .limit(10).map(Candidate::title).toList();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("topic", cleanTopic);
        result.put("format", resolvedFormat);
        result.put("searchedSince", today.minusYears(1).toString());
        result.put("ideas", scorer.ideas(outliers, suggestions, ownTitles, topicWords, winners, cleanTopic));
        result.put("outliers", outliers);
        result.put("titlePatterns", scorer.titlePatterns(winnerTitles, ownTitles));
        result.put("suggestions", suggestions.stream().map(s -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("phrase", s);
            row.put("coveredByYou", scorer.coveredBy(s, ownTitles, ownTitles.stream().map(scorer::keywords).toList(), topicWords) != null);
            return row;
        }).toList());
        result.put("yourVideosChecked", ownTitles.size());
        notes.add("Outliers are videos from the last 12 months with at least " + (int) IdeaScorer.OUTLIER_MULTIPLE
                + "× as many views as their channel has subscribers (channels under 1,000 subscribers are counted as 1,000). They show topics that travel beyond a channel's own audience.");
        notes.add("\"Covered by you\" compares title words only, ignoring the topic itself; check the matching title before skipping an idea.");
        notes.add("Search suggestions show what people type, not how many search it. Each run uses about 104 of your 10,000 daily YouTube API quota units.");
        result.put("notes", notes);
        return result;
    }

    private List<Candidate> searchCandidates(String topic, String format, LocalDate today, String myChannelId) {
        String publishedAfter = OffsetDateTime.of(today.minusYears(1).atStartOfDay(), ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("part", "snippet");
        params.put("type", "video");
        params.put("order", "viewCount");
        params.put("maxResults", String.valueOf(SEARCH_RESULTS));
        params.put("q", topic);
        params.put("publishedAfter", publishedAfter);
        if ("shorts".equals(format)) params.put("videoDuration", "short");
        JsonNode search = dataApi("/search", params);
        List<String> ids = new ArrayList<>();
        search.path("items").forEach(item -> {
            String id = item.path("id").path("videoId").asText("");
            if (!id.isBlank()) ids.add(id);
        });
        if (ids.isEmpty()) return List.of();

        JsonNode videos = dataApi("/videos", Map.of("part", "snippet,contentDetails,statistics", "id", String.join(",", ids)));
        Set<String> channelIds = new LinkedHashSet<>();
        videos.path("items").forEach(v -> channelIds.add(v.path("snippet").path("channelId").asText("")));
        Map<String, Long> subscribers = new LinkedHashMap<>();
        channelIds.remove("");
        if (!channelIds.isEmpty()) {
            dataApi("/channels", Map.of("part", "statistics", "id", String.join(",", channelIds))).path("items").forEach(c -> {
                JsonNode stats = c.path("statistics");
                if (!stats.path("hiddenSubscriberCount").asBoolean(false) && stats.has("subscriberCount")) {
                    subscribers.put(c.path("id").asText(), stats.path("subscriberCount").asLong());
                }
            });
        }

        List<Candidate> candidates = new ArrayList<>();
        for (JsonNode v : videos.path("items")) {
            JsonNode snippet = v.path("snippet");
            String channelId = snippet.path("channelId").asText("");
            if (channelId.equals(myChannelId)) continue;
            long seconds = durationSeconds(v.path("contentDetails").path("duration").asText(""));
            if ("shorts".equals(format) && seconds > SHORTS_MAX_SECONDS) continue;
            if ("long-form".equals(format) && seconds <= SHORTS_MAX_SECONDS) continue;
            LocalDate published;
            try { published = OffsetDateTime.parse(snippet.path("publishedAt").asText()).toLocalDate(); }
            catch (RuntimeException e) { continue; }
            candidates.add(new Candidate(v.path("id").asText(), snippet.path("title").asText(""), channelId,
                    snippet.path("channelTitle").asText(""), v.path("statistics").path("viewCount").asLong(0),
                    published, seconds, subscribers.get(channelId)));
        }
        return candidates;
    }

    private List<String> ownTitles(List<String> notes) {
        try {
            List<String> ids = youTubeDataService.getAllVideoIds();
            if (ids.size() > MAX_OWN_VIDEOS) ids = ids.subList(0, MAX_OWN_VIDEOS);
            return youTubeDataService.getVideoMeta(ids).values().stream().map(VideoMeta::getTitle)
                    .filter(t -> t != null && !t.isBlank()).toList();
        } catch (RuntimeException ex) {
            log.debug("Could not list own uploads: {}", ex.getMessage());
            notes.add("Your uploads could not be listed, so coverage checks are skipped.");
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<OwnWinner> ownWinners(LocalDate today, List<String> notes) {
        try {
            LocalDate end = today.minusDays(AnalyticsDateRangeResolver.DEFAULT_REPORTING_LAG_DAYS);
            Map<String, Object> top = studioReportsService.topVideos(end.minusDays(364).toString(), end.toString(), 5, "subscribersGained");
            List<OwnWinner> winners = new ArrayList<>();
            Object rows = top.get("rows");
            if (rows instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> row)) continue;
                    winners.add(new OwnWinner(String.valueOf(row.get("video")), String.valueOf(row.get("title")),
                            asLong(row.get("subscribersGained")), asLong(row.get("views"))));
                }
            }
            return winners;
        } catch (RuntimeException ex) {
            log.debug("Could not load own top videos: {}", ex.getMessage());
            notes.add("Your top subscriber-winning videos could not be loaded, so follow-up ideas are skipped.");
            return List.of();
        }
    }

    private List<String> suggestions(String topic, List<String> notes) {
        try {
            List<String> out = new ArrayList<>();
            publicApiService.searchSuggestions(topic).path("suggestions").forEach(n -> out.add(n.asText()));
            return out;
        } catch (RuntimeException ex) {
            notes.add("YouTube search suggestions were unavailable.");
            return List.of();
        }
    }

    private JsonNode dataApi(String endpoint, Map<String, String> params) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(DATA_API + endpoint);
        params.forEach((key, value) -> { if (value != null && !value.isBlank()) builder.queryParam(key, value); });
        JsonNode response = youTubeWebClient.get().uri(builder.build().encode().toUri()).retrieve().bodyToMono(JsonNode.class).block();
        return response == null ? objectMapper.createObjectNode() : response;
    }

    private static long durationSeconds(String iso) {
        try { return iso == null || iso.isBlank() ? 0 : Duration.parse(iso).getSeconds(); }
        catch (RuntimeException e) { return 0; }
    }

    private static long asLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        try { return value == null ? 0 : Long.parseLong(String.valueOf(value)); } catch (NumberFormatException e) { return 0; }
    }
}
