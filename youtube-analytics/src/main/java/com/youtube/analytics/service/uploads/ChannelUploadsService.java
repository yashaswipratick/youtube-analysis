package com.youtube.analytics.service.uploads;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.YouTubeDataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** The channel's recent uploads with publish date (Pacific Time, as Analytics reports days) and format. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelUploadsService {

    private static final String DATA_API = "https://www.googleapis.com/youtube/v3";
    /** Up to 3 minutes counts as a Short, as on YouTube since October 2024. */
    public static final long SHORTS_MAX_SECONDS = 180;

    private final WebClient youTubeWebClient;
    private final ObjectMapper objectMapper;
    private final YouTubeDataService youTubeDataService;

    public record Upload(String videoId, String title, LocalDate publishedOn, long durationSeconds, boolean isShort) { }

    /** The latest {@code max} uploads, newest first. Costs one Data API unit per 50 videos. */
    public List<Upload> recentUploads(int max) {
        List<String> ids = youTubeDataService.getAllVideoIds();
        if (ids.size() > max) ids = ids.subList(0, max);
        List<Upload> uploads = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 50) {
            List<String> batch = ids.subList(i, Math.min(ids.size(), i + 50));
            for (JsonNode v : dataApi("/videos", Map.of("part", "snippet,contentDetails", "id", String.join(",", batch))).path("items")) {
                try {
                    long seconds = durationSeconds(v.path("contentDetails").path("duration").asText(""));
                    LocalDate published = OffsetDateTime.parse(v.path("snippet").path("publishedAt").asText())
                            .atZoneSameInstant(AnalyticsDateRangeResolver.REPORTING_ZONE).toLocalDate();
                    uploads.add(new Upload(v.path("id").asText(), v.path("snippet").path("title").asText(""),
                            published, seconds, seconds > 0 && seconds <= SHORTS_MAX_SECONDS));
                } catch (RuntimeException ex) {
                    log.debug("Skipping upload without a usable date: {}", ex.getMessage());
                }
            }
        }
        uploads.sort(Comparator.comparing(Upload::publishedOn).reversed());
        return uploads;
    }

    private JsonNode dataApi(String endpoint, Map<String, String> params) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(DATA_API + endpoint);
        params.forEach((key, value) -> { if (value != null && !value.isBlank()) builder.queryParam(key, value); });
        JsonNode response = youTubeWebClient.get().uri(builder.build().encode().toUri()).retrieve().bodyToMono(JsonNode.class).block();
        return response == null ? objectMapper.createObjectNode() : response;
    }

    private static long durationSeconds(String iso) {
        try { return iso == null || iso.isBlank() ? 0 : Duration.parse(iso).getSeconds(); } catch (RuntimeException e) { return 0; }
    }
}
