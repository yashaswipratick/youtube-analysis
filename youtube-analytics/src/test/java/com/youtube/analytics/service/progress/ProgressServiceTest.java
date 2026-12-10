package com.youtube.analytics.service.progress;

import com.youtube.analytics.service.YouTubePublicApiService;
import com.youtube.analytics.service.progress.ProgressStore.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProgressServiceTest {

    private ProgressStore store;
    private ProgressService service;
    private final String week = ProgressService.weekOf(LocalDate.now(com.youtube.analytics.service.AnalyticsDateRangeResolver.REPORTING_ZONE)).toString();

    @BeforeEach
    void setUp() {
        store = mock(ProgressStore.class);
        when(store.get(anyString(), any(), anyString())).thenReturn(Optional.empty());
        service = new ProgressService(store, mock(YouTubePublicApiService.class));
    }

    @Test
    void weekStartsOnMonday() {
        assertThat(ProgressService.weekOf(LocalDate.of(2026, 12, 10))).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(ProgressService.weekOf(LocalDate.of(2026, 12, 7))).isEqualTo(LocalDate.of(2026, 12, 7));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsActionsFromEarlierInTheWeekAndReturnsTickedOnes() {
        when(store.get("me", Kind.WEEK, week)).thenReturn(Optional.of(Map.of("actions",
                List.of(Map.of("id", "publish-1", "title", "Publish a long-form video", "area", "PUBLISH", "priority", "HIGH")))));
        when(store.get("me", Kind.WEEK_ACTIONS, week)).thenReturn(Optional.of(Map.of("doneIds", List.of("publish-1"))));
        Map<String, Object> plan = Map.of("growth", Map.of("currentSubscribers", 1240L, "netLast28Days", 84L),
                "actions", List.of(Map.of("id", "shorts-2", "title", "Post 2 more Shorts", "area", "PUBLISH", "priority", "MEDIUM")));

        Set<String> done = service.recordWeek("me", plan);

        assertThat(done).containsExactly("publish-1");
        ArgumentCaptor<Map<String, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(store).save(eq("me"), eq(Kind.WEEK), eq(week), saved.capture());
        assertThat((List<Map<String, Object>>) saved.getValue().get("actions")).extracting(a -> a.get("id")).containsExactly("publish-1", "shorts-2");
        assertThat(saved.getValue()).containsEntry("subscribers", 1240L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void ticksAndUnticksActions() {
        when(store.get("me", Kind.WEEK_ACTIONS, week)).thenReturn(Optional.of(Map.of("doneIds", List.of("a"))));
        service.setActionDone("me", "b", true);
        ArgumentCaptor<Map<String, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(store).save(eq("me"), eq(Kind.WEEK_ACTIONS), eq(week), saved.capture());
        assertThat((List<String>) saved.getValue().get("doneIds")).containsExactly("a", "b");
    }

    @Test
    void recordingFailuresNeverBreakThePage() {
        doThrow(new IllegalStateException("Cassandra down")).when(store).save(anyString(), any(), anyString(), any());
        Map<String, Object> checkup = Map.of("status", "READY", "video", Map.of("videoId", "v1"), "window", Map.of("ageDays", 7));
        assertThatCode(() -> service.recordCheckup("me", checkup)).doesNotThrowAnyException();
        assertThatCode(() -> service.recordSpeaking("me", Map.of("video", Map.of("videoId", "v1")))).doesNotThrowAnyException();
        assertThat(service.recordWeek("me", Map.of())).isEmpty();
    }

    @Test
    void skipsRecordingWithoutASignedInCreatorOrWhenTheCheckupIsNotReady() {
        service.recordCheckup(null, Map.of("status", "READY"));
        service.recordCheckup("me", Map.of("status", "TOO_EARLY"));
        verify(store, never()).save(anyString(), any(), anyString(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void progressCountsTickedActionsPerWeek() {
        when(store.list("me", Kind.WEEK)).thenReturn(List.of(Map.of("weekOf", "2026-12-07", "subscribers", 1240,
                "actions", List.of(Map.of("id", "a"), Map.of("id", "b"), Map.of("id", "c")))));
        when(store.list("me", Kind.WEEK_ACTIONS)).thenReturn(List.of(Map.of("subjectId", "2026-12-07", "doneIds", List.of("a", "c"))));
        Map<String, Object> p = service.progress("me");
        assertThat((List<Map<String, Object>>) p.get("weeks")).singleElement()
                .satisfies(w -> assertThat(w).containsEntry("actions", 3).containsEntry("actionsDone", 2L));
    }
}
