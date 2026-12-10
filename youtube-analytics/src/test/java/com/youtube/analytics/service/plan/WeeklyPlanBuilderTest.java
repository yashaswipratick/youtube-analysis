package com.youtube.analytics.service.plan;

import com.youtube.analytics.service.plan.WeeklyPlanBuilder.BestVideo;
import com.youtube.analytics.service.plan.WeeklyPlanBuilder.Publishing;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WeeklyPlanBuilderTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private final WeeklyPlanBuilder builder = new WeeklyPlanBuilder();

    private static Map<String, Object> checkup(String area, String priority) {
        return Map.of("status", "READY",
                "video", Map.of("videoId", "v1", "title", "Airport Chaos"),
                "overall", Map.of("headline", "Behind your typical upload at this age.", "verdict", "WEAK"),
                "window", Map.of("ageDays", 7),
                "diagnosis", List.of(Map.of("area", area, "priority", priority, "finding", "Fewer people clicked.", "action", "Test a new thumbnail.")));
    }

    private static Map<String, Object> milestone() {
        return Map.of("currentSubscribers", 1_240L, "goal", 1_000_000L, "progressPercent", 0.12,
                "pace", Map.of("last28Days", Map.of("net", 84L, "netPerDay", 3.0)),
                "target", Map.of("targetDate", "2031-12-31", "onTrack", false, "requiredNetPerDay", 545.1, "paceMultipleNeeded", 181.7));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> actions(Map<String, Object> plan) {
        return (List<Map<String, Object>>) plan.get("actions");
    }

    @Test
    @SuppressWarnings("unchecked")
    void putsTheLatestUploadFixFirstAndSummarisesGrowth() {
        Map<String, Object> plan = builder.build(milestone(), checkup("PACKAGING", "HIGH"), null,
                new Publishing(1, 3, TODAY.minusDays(2), TODAY.minusDays(1)), new BestVideo("w1", "Coorg EP 1", 42), TODAY);
        List<Map<String, Object>> actions = actions(plan);
        assertThat(actions.get(0)).containsEntry("area", "LATEST_UPLOAD").containsEntry("link", "#/video/checkup").containsEntry("videoId", "v1");
        assertThat((String) actions.get(0).get("detail")).isEqualTo("Fewer people clicked. Test a new thumbnail.");
        assertThat(actions).extracting(a -> a.get("area")).containsExactly("LATEST_UPLOAD", "FILM_NEXT");
        Map<String, Object> growth = (Map<String, Object>) plan.get("growth");
        assertThat(growth).containsEntry("netLast28Days", 84L).containsEntry("onTrack", false).containsEntry("paceMultipleNeeded", 181.7);
    }

    @Test
    void asksForUploadsWhenThePublishingRhythmSlips() {
        Map<String, Object> plan = builder.build(null, null, null,
                new Publishing(0, 1, TODAY.minusDays(16), TODAY.minusDays(3)), null, TODAY);
        assertThat(actions(plan)).extracting(a -> a.get("title"))
                .containsExactly("Publish a long-form video", "Post 2 more Shorts this week");
        assertThat(actions(plan).get(0)).containsEntry("priority", "HIGH");
        assertThat((String) actions(plan).get(0).get("detail")).contains("16 days ago");
    }

    @Test
    void usesTheFirstSpecificShortsAdviceAndSkipsGenericOnes() {
        Map<String, Object> shorts = Map.of("status", "READY", "recommendations", List.of(
                Map.of("area", "CONSISTENCY", "priority", "MEDIUM", "finding", "You posted Shorts in 1 of the last 4 weeks.", "action", "Pick a rhythm."),
                Map.of("area", "HOOK", "priority", "HIGH", "finding", "On a typical Short, viewers watch 55% of it: most swipe away before the end.", "action", "Open on the payoff.")));
        Map<String, Object> plan = builder.build(null, null, shorts, null, null, TODAY);
        assertThat(actions(plan)).singleElement().satisfies(a -> {
            assertThat(a).containsEntry("area", "SHORTS").containsEntry("priority", "HIGH");
            assertThat((String) a.get("title")).isEqualTo("Shorts: On a typical Short, viewers watch 55% of it: most swipe away before the end");
        });
    }

    @Test
    void stillWorksWhenEverythingIsUnavailable() {
        Map<String, Object> plan = builder.build(null, null, null, null, null, TODAY);
        assertThat(actions(plan)).isEmpty();
        assertThat(plan).containsEntry("growth", null).containsEntry("latestUpload", null);
    }
}
