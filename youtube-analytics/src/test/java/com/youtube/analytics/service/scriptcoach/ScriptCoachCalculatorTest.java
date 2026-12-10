package com.youtube.analytics.service.scriptcoach;

import com.youtube.analytics.service.scriptcoach.ScriptCoachCalculator.SpeakingProfile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ScriptCoachCalculatorTest {

    private final ScriptCoachCalculator calc = new ScriptCoachCalculator();

    private static Map<String, Object> section(String id, String title, String script) {
        return Map.of("id", id, "title", title, "type", "On-camera", "script", script);
    }

    @Test
    void profileUsesRecentPaceAndBestOpening() {
        SpeakingProfile p = calc.profile(List.of(
                Map.of("publishedOn", "2026-10-01", "wordsPerMinute", 230.0, "retentionAt30sPercent", 30.0, "title", "Old"),
                Map.of("publishedOn", "2026-11-01", "wordsPerMinute", 180.0, "retentionAt30sPercent", 55.0, "firstWordAtSeconds", 1.0, "title", "Best"),
                Map.of("publishedOn", "2026-11-15", "wordsPerMinute", 160.0, "retentionAt30sPercent", 40.0, "title", "B"),
                Map.of("publishedOn", "2026-12-01", "wordsPerMinute", 140.0, "retentionAt30sPercent", 42.0, "title", "C",
                        "focusArea", "FILLERS", "focus", "Fewer \"matlab\".")));
        assertThat(p.wordsPerMinute()).isEqualTo(160.0);
        assertThat(p.bestOpeningTitle()).isEqualTo("Best");
        assertThat(p.focusArea()).isEqualTo("FILLERS");
        assertThat(calc.profile(List.of())).isEqualTo(SpeakingProfile.none());
    }

    @Test
    @SuppressWarnings("unchecked")
    void draftHasFiveActSectionsAndAHookNoteFromYourNumbers() {
        SpeakingProfile p = new SpeakingProfile(160.0, "FILLERS", "Fewer \"matlab\".", "Coorg Ep 1", 55.0, 1.0);
        Map<String, Object> ep = calc.draftEpisode("Coorg in monsoon on ₹5,000", "Coorg", "3 outliers, none from you", p);
        List<Map<String, Object>> sections = (List<Map<String, Object>>) ep.get("sections");
        assertThat(ep).containsEntry("title", "Coorg in monsoon on ₹5,000");
        assertThat(sections).hasSize(7).allSatisfy(s -> assertThat(s).containsEntry("script", "").containsKey("id"));
        assertThat((String) sections.get(0).get("notes")).contains("about 40 words").contains("\"Coorg Ep 1\": 55% still watching")
                .contains("Fewer \"matlab\".");
        assertThat((String) ep.get("notes")).contains("Coorg in monsoon on ₹5,000").contains("topic: Coorg").contains("3 outliers");
    }

    @Test
    void workingTitlesComeFromTheIdeaWording() {
        assertThat(ScriptCoachCalculator.episodeTitle("Make your own version of \"Coorg on a budget: 3 days for ₹5000\"")).isEqualTo("Coorg on a budget: 3 days for ₹5000");
        assertThat(ScriptCoachCalculator.episodeTitle("A video that answers the search \"coorg in december\"")).isEqualTo("Coorg in december");
        assertThat(ScriptCoachCalculator.episodeTitle("A follow-up to \"Drove 60 Kms For Idli\": the next part, a deeper dive")).isEqualTo("Drove 60 Kms For Idli: part 2");
        assertThat(ScriptCoachCalculator.episodeTitle("My own idea")).isEqualTo("My own idea");
    }

    @Test
    void countsWrittenFillersInEnglishAndHindi() {
        assertThat(ScriptCoachCalculator.fillers("So basically, you know, it was basically मतलब बहुत अच्छा. Actually!"))
                .containsEntry("basically", 2).containsEntry("you know", 1).containsEntry("मतलब", 1).containsEntry("actually", 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void flagsALongOpeningThatStartsWithAGreeting() {
        String hook = "Hello guys welcome back to my channel. " + "word ".repeat(80);
        Map<String, Object> r = calc.check(List.of(section("s1", "Opening", hook), section("s2", "Act 1", "Short line.")),
                new SpeakingProfile(150.0, null, null, null, null, null));
        Map<String, Object> opening = (Map<String, Object>) r.get("opening");
        assertThat(opening).containsEntry("startsWithGreeting", true).containsEntry("section", "Opening");
        assertThat((double) opening.get("seconds")).isGreaterThan(30);
        assertThat((List<Map<String, Object>>) r.get("recommendations")).extracting(m -> m.get("area") + ":" + m.get("priority"))
                .contains("OPENING:HIGH");
        assertThat((List<Map<String, Object>>) r.get("recommendations")).filteredOn(m -> "OPENING".equals(m.get("area"))).hasSize(2);
        assertThat((List<Map<String, Object>>) r.get("recommendations")).extracting(m -> m.get("priority")).isSortedAccordingTo(
                java.util.Comparator.comparingInt(x -> List.of("HIGH", "MEDIUM", "LOW").indexOf(x)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTightOpeningPassesAndTimingUsesYourPace() {
        Map<String, Object> r = calc.check(List.of(section("s1", "Opening", "This waterfall is only open 3 weeks a year. We made it.")),
                new SpeakingProfile(120.0, "PACE", "Slow down.", null, null, null));
        assertThat((Map<String, Object>) r.get("summary")).containsEntry("words", 12).containsEntry("estimatedSeconds", 6.0)
                .containsEntry("paceFromHistory", true);
        assertThat((Map<String, Object>) r.get("opening")).containsEntry("startsWithGreeting", false)
                .containsEntry("firstLine", "This waterfall is only open 3 weeks a year");
        assertThat((List<Map<String, Object>>) r.get("recommendations")).extracting(m -> m.get("area")).containsExactly("PACE");
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyScriptAndLongSentences() {
        Map<String, Object> empty = calc.check(List.of(section("s1", "Opening", "")), SpeakingProfile.none());
        assertThat(empty.get("opening")).isNull();
        assertThat((List<Map<String, Object>>) empty.get("recommendations")).extracting(m -> m.get("area")).containsExactly("SCRIPT");

        Map<String, Object> wordy = calc.check(List.of(section("s1", "Act 2", "word ".repeat(30) + ". Short one.")), SpeakingProfile.none());
        assertThat((Map<String, Object>) wordy.get("summary")).containsEntry("longSentences", 1L).containsEntry("paceFromHistory", false);
    }
}
