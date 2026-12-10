package com.youtube.analytics.service.speaking;

import com.youtube.analytics.service.speaking.SpeechAnalyzer.RetentionPoint;
import com.youtube.analytics.service.speaking.SpeechAnalyzer.Segment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpeechAnalyzerTest {

    private final SpeechAnalyzer analyzer = new SpeechAnalyzer();

    /** A cue every 4 seconds from {@code from} to {@code to}, each lasting 3 seconds, with the same text. */
    private static List<Segment> cues(double from, double to, String text) {
        List<Segment> out = new ArrayList<>();
        for (double t = from; t < to; t += 4) out.add(new Segment(t, t + 3, text));
        return out;
    }

    /** Linear retention from 100% to the given end percentage. */
    private static List<RetentionPoint> linearRetention(double endPercent) {
        List<RetentionPoint> curve = new ArrayList<>();
        for (int i = 0; i <= 100; i++) curve.add(new RetentionPoint(i / 100.0, 1 - (1 - endPercent / 100) * i / 100.0));
        return curve;
    }

    @Test
    @SuppressWarnings("unchecked")
    void measuresWordsPerMinuteFromSpokenTimeOnly() {
        // Six words in each 3-second cue -> 120 words per minute of speech.
        Map<String, Object> r = analyzer.analyze(cues(0, 120, "the river runs past old coffee estates"), 120.0, List.of(), "Coorg coffee estates");
        Map<String, Object> summary = (Map<String, Object>) r.get("summary");
        assertThat(summary.get("wordsPerMinute")).isEqualTo(140.0);
        assertThat(summary.get("paceVerdict")).isEqualTo("COMFORTABLE");
        assertThat(summary.get("narrationCoveragePercent")).isEqualTo(75.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void countsFillersIncludingMultiWordOnesWithoutDoubleCounting() {
        List<Segment> segments = List.of(
                new Segment(0, 5, "So basically, you know, this is the place."),
                new Segment(5, 10, "Um, I mean it is actually huge, you know?"),
                new Segment(10, 15, "Literally the best view."));
        Map<String, Object> r = analyzer.analyze(segments, 15.0, List.of(), "Best view");
        Map<String, Object> fillers = (Map<String, Object>) r.get("fillers");
        assertThat(fillers.get("total")).isEqualTo(7);
        List<Map<String, Object>> counts = (List<Map<String, Object>>) fillers.get("counts");
        assertThat(counts.get(0)).containsEntry("filler", "you know").containsEntry("count", 2);
        // "i mean" must not also count "mean" or anything else.
        assertThat(counts).extracting(c -> c.get("filler")).contains("i mean", "um", "basically", "actually", "literally");
    }

    @Test
    @SuppressWarnings("unchecked")
    void hookFindsLateFirstWordAndLateTitleMention() {
        List<Segment> segments = new ArrayList<>(cues(10, 40, "what a morning out here"));
        segments.add(new Segment(42, 45, "welcome to Coorg everyone"));
        Map<String, Object> r = analyzer.analyze(segments, 100.0, List.of(), "Coorg in monsoon");
        Map<String, Object> hook = (Map<String, Object>) r.get("hook");
        assertThat(hook.get("firstWordAtSeconds")).isEqualTo(10.0);
        assertThat((Map<String, Object>) hook.get("firstTitleMention")).containsEntry("keyword", "coorg").containsEntry("atSeconds", 42.0);
        List<Map<String, Object>> recs = (List<Map<String, Object>>) r.get("recommendations");
        assertThat(recs).extracting(m -> m.get("area")).contains("HOOK");
        assertThat(recs).anyMatch(m -> String.valueOf(m.get("recommendation")).contains("0:10"));
        assertThat(recs).anyMatch(m -> String.valueOf(m.get("recommendation")).contains("\"coorg\" at 0:42"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sectionsAlignWithRetentionAndFlagSteepestDrops() {
        List<Segment> segments = new ArrayList<>(cues(0, 50, "we hike up the hill to the falls"));
        segments.addAll(cues(80, 100, "and here is the waterfall finally")); // 50-80s has no narration
        List<RetentionPoint> curve = new ArrayList<>();
        for (int i = 0; i <= 100; i++) {
            double x = i / 100.0;
            // Gentle decline, then a steep 20-point fall between 50% and 70% of the video.
            double y = x < 0.5 ? 1 - 0.2 * x : x < 0.7 ? 0.9 - (x - 0.5) : 0.7 - 0.1 * (x - 0.7);
            curve.add(new RetentionPoint(x, y));
        }
        Map<String, Object> r = analyzer.analyze(segments, 100.0, curve, "Waterfall hike");
        assertThat(r.get("retentionAligned")).isEqualTo(true);
        List<Map<String, Object>> sections = (List<Map<String, Object>>) r.get("sections");
        assertThat(sections).hasSize(10);
        assertThat(sections.get(5)).containsEntry("steepestDrop", true).containsEntry("dropPoints", 10.0)
                .containsEntry("narrationPercent", 0.0);
        List<Map<String, Object>> recs = (List<Map<String, Object>>) r.get("recommendations");
        assertThat(recs).anyMatch(m -> "RETENTION".equals(m.get("area"))
                && String.valueOf(m.get("recommendation")).contains("very little narration"));
        List<Map<String, Object>> silences = (List<Map<String, Object>>) r.get("silences");
        assertThat(silences.get(0)).containsEntry("fromSeconds", 51.0).containsEntry("toSeconds", 80.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findsRepeatedPhrases() {
        List<Segment> segments = new ArrayList<>();
        for (int i = 0; i < 6; i++) segments.add(new Segment(i * 5, i * 5 + 4, "this view is so beautiful honestly"));
        Map<String, Object> r = analyzer.analyze(segments, 30.0, linearRetention(60), "Hill view");
        List<Map<String, Object>> phrases = (List<Map<String, Object>>) r.get("repeatedPhrases");
        assertThat(phrases).isNotEmpty();
        assertThat(String.valueOf(phrases.get(0).get("phrase"))).contains("beautiful");
        assertThat(phrases.get(0).get("count")).isEqualTo(6);
    }

    @Test
    void untimedTranscriptSkipsTimingSections() {
        Map<String, Object> r = analyzer.analyze(List.of(new Segment(-1, -1, "Um this is basically a plain transcript.")), null, List.of(), "x");
        assertThat(r.get("timed")).isEqualTo(false);
        assertThat(r).doesNotContainKeys("hook", "sections", "silences");
        assertThat(r.get("recommendations")).isNotNull();
    }

    @Test
    void rejectsEmptyTranscript() {
        assertThatThrownBy(() -> analyzer.analyze(List.of(new Segment(0, 1, "  ")), 10.0, List.of(), "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesSrtLineStampsAndPlainText() {
        String srt = """
                1
                00:00:01,500 --> 00:00:04,000
                Hello and <i>welcome</i>

                2
                00:00:04,000 --> 00:00:06,250
                to Coorg
                """;
        List<Segment> cues = TranscriptParser.parse(srt);
        assertThat(cues).hasSize(2);
        assertThat(cues.get(0).start()).isEqualTo(1.5);
        assertThat(cues.get(0).text()).isEqualTo("Hello and welcome");
        assertThat(cues.get(1).end()).isEqualTo(6.25);

        List<Segment> stamped = TranscriptParser.parse("[00:00] Good morning\n[00:05] from the hills\ncontinued line\n[01:10] the end");
        assertThat(stamped).hasSize(3);
        assertThat(stamped.get(1).text()).isEqualTo("from the hills continued line");
        assertThat(stamped.get(1).end()).isEqualTo(70.0);

        List<Segment> plain = TranscriptParser.parse("Just some words without timing.");
        assertThat(plain).hasSize(1);
        assertThat(plain.get(0).start()).isEqualTo(-1.0);
    }

    // ---- Hindi captions with an English title (real-channel case) ----------------------------

    /** A 20-minute Hindi video: opens on music, then speech; viewers leave sharply at 0:15–0:30. */
    private static List<Segment> hindiVideo() {
        List<Segment> out = new ArrayList<>();
        out.add(new Segment(0, 6, "[संगीत]"));
        out.add(new Segment(6, 9, "[संगीत] ही [संगीत] मी [हौसला बढ़ाने की आवाज़]"));
        for (double t = 10; t < 1200; t += 4) {
            out.add(new Segment(t, t + 3, t < 40 ? "भैया ये क्या है मतलब अभी तो एयरपोर्ट पे बहुत भीड़ है यार" : "हम लोग अब डिनर के लिए जा रहे हैं [ __ ] देखते हैं"));
        }
        return out;
    }

    private static List<RetentionPoint> earlyExitRetention() {
        List<RetentionPoint> curve = new ArrayList<>();
        for (int i = 0; i <= 100; i++) {
            double seconds = i * 12.0;   // 100 points over 1,200 seconds
            curve.add(new RetentionPoint(i / 100.0, seconds < 15 ? 0.9 : seconds <= 30 ? 0.5 : 0.45 - i * 0.002));
        }
        return curve;
    }

    @Test
    void keepsHindiWordsWholeAndIgnoresHindiFunctionWordsInRepeatedPhrases() {
        Map<String, Object> r = analyzer.analyze(hindiVideo(), 1200.0, List.of(), "Airport Chaos");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> phrases = (List<Map<String, Object>>) r.get("repeatedPhrases");
        assertThat(phrases).isNotEmpty();
        // Vowel signs stay attached: "डिनर" and "देखते", never fragments like "रह ह".
        assertThat(phrases).allSatisfy(p -> assertThat(String.valueOf(p.get("phrase"))).doesNotContain("रह ह"));
        assertThat(phrases).anySatisfy(p -> assertThat(String.valueOf(p.get("phrase"))).contains("डिनर"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void leavesSoundLabelsOutOfSpeechNumbers() {
        Map<String, Object> r = analyzer.analyze(hindiVideo(), 1200.0, List.of(), "Airport Chaos");
        Map<String, Object> hook = (Map<String, Object>) r.get("hook");
        // The [संगीत]-only cue is not speech; the first real word is "ही" at 0:06.
        assertThat(hook.get("firstWordAtSeconds")).isEqualTo(6.0);
        assertThat((String) hook.get("text")).doesNotContain("संगीत").doesNotContain("[");
        Map<String, Object> labels = (Map<String, Object>) r.get("soundLabels");
        assertThat(labels.get("total")).isEqualTo(4);
        assertThat(((List<Map<String, Object>>) labels.get("counts")).get(0)).containsEntry("label", "संगीत").containsEntry("count", 3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void countsHindiFillers() {
        Map<String, Object> r = analyzer.analyze(hindiVideo(), 1200.0, List.of(), "Airport Chaos");
        List<Map<String, Object>> counts = (List<Map<String, Object>>) ((Map<String, Object>) r.get("fillers")).get("counts");
        assertThat(counts).extracting(c -> c.get("filler")).contains("मतलब", "यार");
    }

    @Test
    @SuppressWarnings("unchecked")
    void skipsTitleCheckWhenTitleAndCaptionsUseDifferentScripts() {
        Map<String, Object> r = analyzer.analyze(hindiVideo(), 1200.0, List.of(), "Airport Chaos, Dinner Surprise");
        Map<String, Object> hook = (Map<String, Object>) r.get("hook");
        assertThat(hook.get("titleCheck")).isEqualTo("DIFFERENT_SCRIPT");
        assertThat((String) hook.get("titleCheckNote")).contains("Latin").contains("Devanagari");
        assertThat((List<Map<String, Object>>) r.get("recommendations"))
                .noneMatch(rec -> String.valueOf(rec.get("recommendation")).contains("never say the title"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void findsTheBiggestExitInTheFirstTwoMinutes() {
        Map<String, Object> r = analyzer.analyze(hindiVideo(), 1200.0, earlyExitRetention(), "Airport Chaos");
        List<Map<String, Object>> opening = (List<Map<String, Object>>) r.get("opening");
        assertThat(opening).hasSize(8);
        Map<String, Object> worst = opening.stream().filter(s -> Boolean.TRUE.equals(s.get("steepestDrop"))).findFirst().orElseThrow();
        assertThat(worst).containsEntry("fromSeconds", 15.0).containsEntry("toSeconds", 30.0);
        assertThat((List<Map<String, Object>>) r.get("recommendations"))
                .anyMatch(rec -> "OPENING".equals(rec.get("area")) && String.valueOf(rec.get("recommendation")).contains("0:15–0:30"));
    }
}
