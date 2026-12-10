package com.youtube.analytics.controller;

import com.youtube.analytics.service.progress.ProgressService;
import com.youtube.analytics.service.scriptcoach.ScriptCoachService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import com.youtube.analytics.service.plan.WeeklyPlanService;
import com.youtube.analytics.service.shorts.ShortsCoachService;
import com.youtube.analytics.service.checkup.UploadCheckupService;
import com.youtube.analytics.service.ideas.IdeaFinderService;
import com.youtube.analytics.service.speaking.SpeakingCoachService;
import com.youtube.analytics.service.growth.GrowthMilestoneService;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;
import com.youtube.analytics.model.CreatorVideoAnalysisRequest;
import com.youtube.analytics.model.TranscriptComparisonRequest;
import com.youtube.analytics.service.TranscriptComparisonService;
import com.youtube.analytics.service.businesslogic.AnalyticsWorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** API facade for the UI workspace workflows. */
@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/youtube-analytics/v1/analytics/workspace")
public class AnalyticsWorkspaceController {
    private final AnalyticsWorkspaceService workspaceService;
    private final TranscriptComparisonService transcriptComparisonService;
    private final GrowthMilestoneService growthMilestoneService;
    private final SpeakingCoachService speakingCoachService;
    private final IdeaFinderService ideaFinderService;
    private final UploadCheckupService uploadCheckupService;
    private final ShortsCoachService shortsCoachService;
    private final WeeklyPlanService weeklyPlanService;
    private final ProgressService progressService;
    private final ScriptCoachService scriptCoachService;
    private final com.youtube.analytics.service.studio.VideoStudioNumbersService videoStudioNumbersService;
    private final com.youtube.analytics.service.YouTubeReachReportingService reachReportingService;

    @GetMapping("/channel/mine")
    public ResponseEntity<Map<String, Object>> myChannel(
            @RequestParam(required = false) Integer lastNDays) {
        return ResponseEntity.ok(workspaceService.channel("mine", lastNDays));
    }

    @GetMapping("/channel/{channelId}")
    public ResponseEntity<Map<String, Object>> channel(
            @PathVariable String channelId,
            @RequestParam(required = false) Integer lastNDays) {
        return ResponseEntity.ok(workspaceService.channel(channelId, lastNDays));
    }

    @GetMapping("/video/{videoId}")
    public ResponseEntity<Map<String, Object>> video(
            @PathVariable String videoId,
            @RequestParam(required = false) Integer lastNDays) {
        return ResponseEntity.ok(workspaceService.video(videoId, lastNDays));
    }

    @GetMapping("/channel/{channelId}/compare")
    public ResponseEntity<Map<String, Object>> compare(
            @PathVariable String channelId,
            @RequestParam(defaultValue = "LONG_FORM") String contentType,
            @RequestParam(defaultValue = "10") Integer count,
            @RequestParam(required = false) Integer lastNDays) {
        return ResponseEntity.ok(workspaceService.compare(channelId, contentType, count, lastNDays));
    }

    @PostMapping("/creator-video-analysis")
    public ResponseEntity<Map<String, Object>> creatorVideoAnalysis(
            @Valid @RequestBody CreatorVideoAnalysisRequest request) {
        return ResponseEntity.ok(transcriptComparisonService.analyzeCreatorVideo(request));
    }

    @PostMapping("/transcript-compare")
    public ResponseEntity<Map<String, Object>> transcriptCompare(
            @Valid @RequestBody TranscriptComparisonRequest request) {
        return ResponseEntity.ok(transcriptComparisonService.compare(request));
    }

    @GetMapping("/reports")
    public ResponseEntity<Map<String, Object>> reports(
            @RequestParam(defaultValue = "mine") String channelId) {
        return ResponseEntity.ok(workspaceService.reports(channelId));
    }

    @GetMapping("/keywords")
    public ResponseEntity<Map<String, Object>> keywords(
            @RequestParam String seed,
            @RequestParam(required = false) Integer lastNDays) {
        return ResponseEntity.ok(workspaceService.keywords(seed, lastNDays));
    }

    /** Progress toward a subscriber goal (1M by default), with pace, projections and milestones. */
    @GetMapping("/growth/milestone")
    public ResponseEntity<Map<String, Object>> growthMilestone(
            @RequestParam(required = false) Long goal,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate) {
        return ResponseEntity.ok(growthMilestoneService.milestone(goal, targetDate));
    }

    /** Speaking Coach analysis of a video's narration, using its own captions. */
    @GetMapping("/speaking/{videoId}")
    public ResponseEntity<Map<String, Object>> speaking(@PathVariable String videoId, @AuthenticationPrincipal OAuth2User principal) {
        Map<String, Object> result = speakingCoachService.analyze(videoId, null);
        progressService.recordSpeaking(ownerIdOrNull(principal), result);
        return ResponseEntity.ok(result);
    }

    /** Speaking Coach analysis using a pasted transcript (SRT, VTT, "[mm:ss] text" lines or plain text). */
    @PostMapping("/speaking/{videoId}")
    public ResponseEntity<Map<String, Object>> speakingWithTranscript(
            @PathVariable String videoId, @RequestBody Map<String, String> body, @AuthenticationPrincipal OAuth2User principal) {
        String transcript = body == null ? null : body.get("transcript");
        if (transcript != null && transcript.length() > 400_000) {
            throw new IllegalArgumentException("transcript is too long (maximum 400,000 characters)");
        }
        Map<String, Object> result = speakingCoachService.analyze(videoId, transcript);
        progressService.recordSpeaking(ownerIdOrNull(principal), result);
        return ResponseEntity.ok(result);
    }

    /** New-upload check-up: one upload against your earlier uploads at the same age. Defaults to the latest long-form video. */
    @GetMapping("/video/checkup")
    public ResponseEntity<Map<String, Object>> uploadCheckup(@RequestParam(required = false) String videoId,
                                                             @AuthenticationPrincipal OAuth2User principal) {
        Map<String, Object> result = uploadCheckupService.checkup(videoId, ownerIdOrNull(principal));
        progressService.recordCheckup(ownerIdOrNull(principal), result);
        return ResponseEntity.ok(result);
    }

    /**
     * Impressions and click-through rate typed in from YouTube Studio, used while the Reporting API has none.
     * Body: {"videoId", "impressions", "clickThroughRatePercent" (1.26 for 1.26%), "ageDays"}.
     */
    @PostMapping("/video/checkup/reach")
    public ResponseEntity<Map<String, Object>> saveCheckupReach(@RequestBody Map<String, Object> body,
                                                                @AuthenticationPrincipal OAuth2User principal) {
        String owner = requireOwner(principal);
        try {
            return ResponseEntity.ok(uploadCheckupService.saveManualReach(owner, text(body, "videoId"),
                    number(body, "impressions") == null ? null : Math.round(number(body, "impressions")),
                    number(body, "clickThroughRatePercent"),
                    number(body, "ageDays") == null ? null : (int) Math.round(number(body, "ageDays"))));
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    /** The YouTube Studio "Content" table numbers for one of your videos; dates default to since publishing. */
    @GetMapping("/video/studio-numbers")
    public ResponseEntity<Map<String, Object>> studioNumbers(@RequestParam String videoId,
                                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) java.time.LocalDate startDate,
                                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) java.time.LocalDate endDate,
                                                             @AuthenticationPrincipal OAuth2User principal) {
        try {
            return ResponseEntity.ok(videoStudioNumbersService.numbers(videoId.trim(), startDate, endDate, ownerIdOrNull(principal)));
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    /** Why impressions and click-through rate are or are not available from the Reporting API. */
    @GetMapping("/reach/status")
    public ResponseEntity<Map<String, Object>> reachStatus() {
        return ResponseEntity.ok(reachReportingService.status());
    }

    private static Double number(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        if (v instanceof Number n) return n.doubleValue();
        if (v == null || v.toString().isBlank()) return null;
        try {
            return Double.parseDouble(v.toString().replace(",", "").replace("%", "").trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a number.");
        }
    }

    /** This week: a short plan from the tracker, the latest upload's check-up, Shorts Coach and recent publishing. */
    @GetMapping("/week")
    public ResponseEntity<Map<String, Object>> week(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate,
            @AuthenticationPrincipal OAuth2User principal) {
        return ResponseEntity.ok(weeklyPlanService.week(targetDate, ownerIdOrNull(principal)));
    }

    /** Progress over time: speaking, upload and weekly-plan history with trends. */
    @GetMapping("/progress")
    public ResponseEntity<Map<String, Object>> progress(@AuthenticationPrincipal OAuth2User principal) {
        return ResponseEntity.ok(progressService.progress(requireOwner(principal)));
    }

    /** Tick or untick one of this week's actions. Body: {"actionId": "...", "done": true}. */
    @PostMapping("/progress/actions")
    public ResponseEntity<Map<String, Object>> actionDone(@RequestBody Map<String, Object> body,
                                                          @AuthenticationPrincipal OAuth2User principal) {
        String actionId = body == null ? null : java.util.Objects.toString(body.get("actionId"), null);
        boolean done = body != null && Boolean.TRUE.equals(body.get("done"));
        return ResponseEntity.ok(progressService.setActionDone(requireOwner(principal), actionId, done));
    }

    /** Step 6: send an idea to VlogScript Studio as a new episode draft. Body: {"idea", "topic", "evidence"}. */
    @PostMapping("/script/draft")
    public ResponseEntity<Map<String, Object>> scriptDraft(@RequestBody Map<String, Object> body,
                                                           @AuthenticationPrincipal OAuth2User principal) {
        String owner = requireOwner(principal);
        try {
            return ResponseEntity.ok(scriptCoachService.draftFromIdea(owner, text(body, "idea"), text(body, "topic"), text(body, "evidence")));
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    /** Episodes in VlogScript Studio, for the Script check picker. */
    @GetMapping("/script/episodes")
    public ResponseEntity<Map<String, Object>> scriptEpisodes(@AuthenticationPrincipal OAuth2User principal) {
        return ResponseEntity.ok(Map.of("episodes", scriptCoachService.episodes(requireOwner(principal))));
    }

    /** Checks a written episode against your speaking: length at your pace, fillers, long sentences, the opening. */
    @GetMapping("/script/check")
    public ResponseEntity<Map<String, Object>> scriptCheck(@RequestParam String tripId, @RequestParam String episodeId,
                                                           @AuthenticationPrincipal OAuth2User principal) {
        String owner = requireOwner(principal);
        try {
            return ResponseEntity.ok(scriptCoachService.check(owner, tripId, episodeId));
        } catch (IllegalArgumentException ex) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
    }

    private static String text(Map<String, Object> body, String key) {
        return body == null || body.get(key) == null ? null : body.get(key).toString();
    }

    /** Shorts Coach: which Shorts turn viewers into subscribers, which lengths work, where viewers swipe away. */
    @GetMapping("/shorts/coach")
    public ResponseEntity<Map<String, Object>> shortsCoach() {
        return ResponseEntity.ok(shortsCoachService.coach());
    }

    /** Idea finder: outliers on a topic, uncovered ideas, title patterns and follow-ups. */
    @GetMapping("/ideas")
    public ResponseEntity<Map<String, Object>> ideas(
            @RequestParam String topic,
            @RequestParam(defaultValue = "all") String format,
            @RequestParam(required = false) Long maxSubscribers) {
        return ResponseEntity.ok(ideaFinderService.findIdeas(topic, format, maxSubscribers));
    }

    @GetMapping("/benchmarks")
    public ResponseEntity<Map<String, Object>> benchmark(@RequestParam String query) {
        return ResponseEntity.ok(workspaceService.benchmark(query));
    }

    /** The signed-in creator's stable Google ID, or null (progress is then simply not recorded). */
    private static String ownerIdOrNull(OAuth2User principal) {
        if (principal == null) return null;
        String subject = java.util.Objects.toString((Object) principal.getAttribute("sub"), "");
        if (subject.isBlank()) subject = java.util.Objects.toString(principal.getName(), "");
        return subject.isBlank() ? null : subject;
    }

    private static String requireOwner(OAuth2User principal) {
        String owner = ownerIdOrNull(principal);
        if (owner == null) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.UNAUTHORIZED, "Sign in with Google to see your progress.");
        return owner;
    }
}
