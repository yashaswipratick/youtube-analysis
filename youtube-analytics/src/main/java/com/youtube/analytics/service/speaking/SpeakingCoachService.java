package com.youtube.analytics.service.speaking;

import com.fasterxml.jackson.databind.JsonNode;
import com.youtube.analytics.model.VideoRetentionAnalyticsResult;
import com.youtube.analytics.service.AnalyticsDateRangeResolver;
import com.youtube.analytics.service.AnalyticsDateRangeResolver.DateRange;
import com.youtube.analytics.service.YouTubeAnalyticsService;
import com.youtube.analytics.service.YouTubePublicApiService;
import com.youtube.analytics.service.speaking.SpeechAnalyzer.RetentionPoint;
import com.youtube.analytics.service.speaking.SpeechAnalyzer.Segment;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Speaking Coach: analyzes how one of the creator's videos is narrated. */
@Slf4j
@Service
@RequiredArgsConstructor
public class SpeakingCoachService {

    private final YouTubePublicApiService publicApiService;
    private final YouTubeAnalyticsService analyticsService;
    private final AnalyticsDateRangeResolver dateRangeResolver;
    private final SpeechAnalyzer analyzer = new SpeechAnalyzer();

    /**
     * @param pastedTranscript optional transcript text (SRT, VTT, "[mm:ss] text" lines or plain text);
     *                         when blank, the video's own captions are fetched.
     */
    public Map<String, Object> analyze(String videoId, String pastedTranscript) {
        JsonNode details = publicApiService.getVideoDetails(videoId);
        String title = details.path("title").asText("");
        long durationMs = details.path("duration_ms").asLong(0);
        Double durationSeconds = durationMs > 0 ? durationMs / 1000.0 : null;

        List<Segment> segments;
        String source;
        if (pastedTranscript != null && !pastedTranscript.isBlank()) {
            segments = TranscriptParser.parse(pastedTranscript);
            source = "PASTED";
        } else {
            segments = captionSegments(details);
            source = "YOUTUBE_CAPTIONS";
        }
        if (segments.isEmpty()) {
            throw new IllegalStateException("No captions could be read for this video. YouTube only shares caption tracks on videos you own; "
                    + "if this is your video, add or publish captions in YouTube Studio, or paste the transcript here.");
        }

        List<RetentionPoint> retention = new ArrayList<>();
        String retentionNote = null;
        try {
            DateRange range = dateRangeResolver.resolveForVideo(videoId, AnalyticsDateRangeResolver.MAX_LAST_N_DAYS);
            VideoRetentionAnalyticsResult curve = analyticsService.getVideoRetentionAnalytics(
                    videoId, range.startDateText(), range.endDateText());
            if (curve != null && curve.getRetention() != null) {
                curve.getRetention().stream()
                        .filter(p -> p.getElapsedVideoTimeRatio() != null && p.getAudienceWatchRatio() != null)
                        .forEach(p -> retention.add(new RetentionPoint(p.getElapsedVideoTimeRatio(), p.getAudienceWatchRatio())));
            }
            if (retention.isEmpty()) retentionNote = "YouTube returned no retention curve for this video yet (new or low-view videos often have none).";
        } catch (RuntimeException ex) {
            log.debug("Retention unavailable for {}: {}", videoId, ex.getMessage());
            retentionNote = "Retention data is only available for videos on the signed-in channel.";
        }

        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> video = new LinkedHashMap<>();
        video.put("videoId", videoId);
        video.put("title", title);
        video.put("durationSeconds", durationSeconds);
        result.put("video", video);
        result.put("transcriptSource", source);
        result.putAll(analyzer.analyze(segments, durationSeconds, retention, title));
        List<String> notes = new ArrayList<>();
        if (retentionNote != null) notes.add(retentionNote);
        if (!Boolean.TRUE.equals(result.get("timed"))) {
            notes.add("The transcript has no timestamps, so pace, the hook and the retention match cannot be measured. Paste SRT/VTT captions or lines starting with [mm:ss].");
        }
        notes.add("This analysis uses words and timestamps only. Tone, energy and emphasis need the audio and are not measured.");
        result.put("notes", notes);
        return result;
    }

    private List<Segment> captionSegments(JsonNode details) {
        List<Segment> segments = new ArrayList<>();
        JsonNode cues = details.path("transcript");
        if (!cues.isArray()) return segments;
        for (JsonNode cue : cues) {
            String text = cue.path("text").asText("").trim();
            if (text.isBlank()) continue;
            double start = cue.path("start_ms").asDouble(-1000) / 1000.0;
            double end = cue.path("end_ms").asDouble(-1000) / 1000.0;
            segments.add(new Segment(start, Math.max(start, end), text));
        }
        return segments;
    }
}
