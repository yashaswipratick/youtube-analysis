package com.youtube.analytics.controller;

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
    public ResponseEntity<Map<String, Object>> speaking(@PathVariable String videoId) {
        return ResponseEntity.ok(speakingCoachService.analyze(videoId, null));
    }

    /** Speaking Coach analysis using a pasted transcript (SRT, VTT, "[mm:ss] text" lines or plain text). */
    @PostMapping("/speaking/{videoId}")
    public ResponseEntity<Map<String, Object>> speakingWithTranscript(
            @PathVariable String videoId, @RequestBody Map<String, String> body) {
        String transcript = body == null ? null : body.get("transcript");
        if (transcript != null && transcript.length() > 400_000) {
            throw new IllegalArgumentException("transcript is too long (maximum 400,000 characters)");
        }
        return ResponseEntity.ok(speakingCoachService.analyze(videoId, transcript));
    }

    /** New-upload check-up: one upload against your earlier uploads at the same age. Defaults to the latest long-form video. */
    @GetMapping("/video/checkup")
    public ResponseEntity<Map<String, Object>> uploadCheckup(@RequestParam(required = false) String videoId) {
        return ResponseEntity.ok(uploadCheckupService.checkup(videoId));
    }

    /** This week: a short plan from the tracker, the latest upload's check-up, Shorts Coach and recent publishing. */
    @GetMapping("/week")
    public ResponseEntity<Map<String, Object>> week(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate) {
        return ResponseEntity.ok(weeklyPlanService.week(targetDate));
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
}
