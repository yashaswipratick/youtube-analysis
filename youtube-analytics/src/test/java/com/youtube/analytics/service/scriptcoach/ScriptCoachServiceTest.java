package com.youtube.analytics.service.scriptcoach;

import com.youtube.analytics.service.progress.ProgressStore;
import com.youtube.analytics.service.vlogscript.VlogScriptStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScriptCoachServiceTest {

    private VlogScriptStore scripts;
    private ProgressStore progress;
    private ScriptCoachService service;

    @BeforeEach
    void setUp() {
        scripts = mock(VlogScriptStore.class);
        progress = mock(ProgressStore.class);
        when(progress.list(any(), any())).thenReturn(List.of());
        service = new ScriptCoachService(scripts, progress);
    }

    @Test
    @SuppressWarnings("unchecked")
    void firstDraftCreatesTheIdeaDraftsTrip() {
        when(scripts.getTrip("me", ScriptCoachService.IDEAS_TRIP_ID)).thenReturn(Optional.empty());
        Map<String, Object> r = service.draftFromIdea("me", "Coorg in monsoon", "Coorg", null);
        ArgumentCaptor<Map<String, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(scripts).saveTrip(eq("me"), saved.capture());
        assertThat(saved.getValue()).containsEntry("id", "idea-drafts").containsEntry("name", "Idea drafts").containsKey("clientUpdatedAt");
        assertThat((List<Map<String, Object>>) saved.getValue().get("episodes")).singleElement()
                .satisfies(e -> assertThat(e).containsEntry("title", "Coorg in monsoon"));
        assertThat(r).containsEntry("tripId", "idea-drafts").containsEntry("title", "Coorg in monsoon");
    }

    @Test
    @SuppressWarnings("unchecked")
    void laterDraftsKeepTheEpisodesAlreadyThere() {
        when(scripts.getTrip("me", "idea-drafts")).thenReturn(Optional.of(Map.of("id", "idea-drafts", "name", "Idea drafts",
                "episodes", List.of(Map.of("id", "episode-old", "title", "Old idea", "sections", List.of())))));
        service.draftFromIdea("me", "New idea", null, null);
        ArgumentCaptor<Map<String, Object>> saved = ArgumentCaptor.forClass(Map.class);
        verify(scripts).saveTrip(eq("me"), saved.capture());
        assertThat((List<Map<String, Object>>) saved.getValue().get("episodes")).extracting(e -> e.get("title")).containsExactly("Old idea", "New idea");
    }

    @Test
    void rejectsAnEmptyIdeaAndAMissingEpisode() {
        assertThatThrownBy(() -> service.draftFromIdea("me", " ", null, null)).isInstanceOf(IllegalArgumentException.class);
        when(scripts.getTrip("me", "t1")).thenReturn(Optional.of(Map.of("id", "t1", "episodes", List.of())));
        assertThatThrownBy(() -> service.check("me", "t1", "nope")).hasMessageContaining("Episode not found");
    }

    @Test
    void checkReadsTheEpisodeAndStillWorksWhenHistoryFails() {
        when(progress.list(any(), any())).thenThrow(new IllegalStateException("Cassandra down"));
        when(scripts.getTrip("me", "t1")).thenReturn(Optional.of(Map.of("id", "t1", "name", "Coorg",
                "episodes", List.of(Map.of("id", "e1", "title", "Ep 1", "sections", List.of(Map.of("id", "s1", "title", "Hook", "script", "Basically we made it.")))))));
        Map<String, Object> r = service.check("me", "t1", "e1");
        assertThat(r).containsKeys("summary", "opening", "sections", "recommendations");
        assertThat(r.get("speaking")).isNull();
    }

    @Test
    void listsEpisodesWithWordCounts() {
        when(scripts.listTrips("me")).thenReturn(List.of(Map.of("id", "t1", "name", "Coorg", "episodes",
                List.of(Map.of("id", "e1", "title", "Ep 1", "sections", List.of(Map.of("script", "one two three")))))));
        assertThat(service.episodes("me")).singleElement().satisfies(e -> assertThat(e).containsEntry("words", 3).containsEntry("tripName", "Coorg"));
    }
}
