package com.youtube.analytics.service.speaking;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic analysis of how a video is narrated, from its transcript and (optionally)
 * its audience retention curve: speaking pace, filler words, the opening hook, repeated
 * phrases, silent stretches, and how each tenth of the video held the audience.
 *
 * <p>It works on words and timestamps only. Tone, energy and emphasis need the audio and
 * are out of scope. Auto-generated captions usually drop "um" and "uh", so filler counts
 * from them are a lower bound.
 */
public class SpeechAnalyzer {

    /** One caption cue. start/end are seconds; both are negative for untimed text. */
    public record Segment(double start, double end, String text) { }

    /** One retention point: share of the video elapsed (0–1) and audience watch ratio. */
    public record RetentionPoint(double elapsedRatio, double watchRatio) { }

    static final int SECTIONS = 10;
    private static final double SILENCE_SECONDS = 5.0;
    private static final double HOOK_SECONDS = 30.0;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}']+");
    /** Caption sound labels such as [Music], [संगीत], [Applause] and the censored-word marker [ __ ]. */
    private static final Pattern SOUND_LABEL = Pattern.compile("\\[[^\\]]*\\]|♪+");
    private static final Pattern DEVANAGARI = Pattern.compile("\\p{IsDevanagari}");
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");
    private static final double OPENING_SECONDS = 120.0;
    private static final double OPENING_STEP = 15.0;
    // Multi-word fillers are listed first so they are matched before their parts.
    private static final List<String> FILLERS = List.of(
            "you know", "i mean", "kind of", "sort of", "so yeah",
            "um", "umm", "uh", "uhh", "hmm", "basically", "actually", "literally", "matlab",
            // Hindi, in Devanagari as YouTube writes Hindi captions.
            "वो क्या है", "क्या बोलते हैं", "यू नो", "आई मीन", "मतलब", "यार", "हम्म", "उम्म", "अं", "बेसिकली", "एक्चुअली", "लिटरली");
    private static final Set<String> STOPWORDS = Set.of(
            "a", "an", "the", "and", "or", "but", "so", "to", "of", "in", "on", "at", "for", "with", "is", "are",
            "was", "were", "be", "been", "it", "its", "it's", "this", "that", "these", "those", "i", "we", "you", "he", "she",
            "they", "me", "us", "my", "our", "your", "their", "his", "her", "them", "as", "from", "by", "there", "here", "then",
            "than", "just", "very", "also", "not", "no", "yes", "do", "did", "have", "has", "had", "can", "will", "would", "could",
            "if", "what", "which", "who", "how", "all", "about", "up", "out", "into", "over", "get", "got", "going", "go", "one",
            "now", "let's", "let", "i'm", "we're", "you're", "don't", "am", "some", "more", "really", "like",
            // Common Hindi function words.
            "है", "हैं", "था", "थे", "थी", "हो", "रहा", "रहे", "रही", "के", "की", "का", "को", "में", "से", "पे", "पर", "और",
            "तो", "ये", "वो", "यह", "वह", "भी", "ही", "ना", "नहीं", "कि", "एक", "मैं", "हम", "आप", "तुम", "क्या", "जो", "कर",
            "करके", "लिए", "बहुत", "अभी", "फिर", "चलो", "ठीक", "हां", "ओके", "गया", "गए", "गई", "दे", "ले", "जा", "सब", "कुछ");

    public Map<String, Object> analyze(List<Segment> segments, Double durationSeconds,
                                       List<RetentionPoint> retention, String title) {
        List<Segment> raw = segments == null ? List.of() : segments.stream()
                .filter(s -> s.text() != null && !s.text().isBlank()).toList();
        if (raw.isEmpty()) throw new IllegalArgumentException("The transcript is empty.");
        // Sound labels are not speech: count them separately and measure only what was said.
        Map<String, Integer> labels = new LinkedHashMap<>();
        List<Segment> cues = new ArrayList<>();
        for (Segment s : raw) {
            Matcher m = SOUND_LABEL.matcher(s.text());
            while (m.find()) {
                String label = m.group().replaceAll("[\\[\\]]", "").trim();
                if (!label.isEmpty() && !label.matches("_+")) labels.merge(label.startsWith("♪") ? "♪" : label, 1, Integer::sum);
            }
            String spoken = SOUND_LABEL.matcher(s.text()).replaceAll(" ").replaceAll("\\s+", " ").trim();
            if (!words(spoken).isEmpty()) cues.add(new Segment(s.start(), s.end(), spoken));
        }
        if (cues.isEmpty()) throw new IllegalArgumentException("The captions contain only sound labels such as [Music], no speech.");
        boolean timed = cues.stream().allMatch(s -> s.start() >= 0);
        if (timed) cues = cues.stream().sorted(Comparator.comparingDouble(Segment::start)).toList();
        double lastEnd = timed ? cues.stream().mapToDouble(s -> Math.max(s.start(), s.end())).max().orElse(0) : 0;
        double duration = durationSeconds != null && durationSeconds > 0 ? durationSeconds : lastEnd;
        List<RetentionPoint> curve = retention == null ? List.of() : retention.stream()
                .sorted(Comparator.comparingDouble(RetentionPoint::elapsedRatio)).toList();

        String fullText = cues.stream().map(Segment::text).collect(Collectors.joining(" "));
        int words = countWords(fullText);
        double speaking = timed ? cues.stream().mapToDouble(s -> Math.max(0, s.end() - s.start())).sum() : 0;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timed", timed);
        result.put("soundLabels", Map.of(
                "total", labels.values().stream().mapToInt(Integer::intValue).sum(),
                "counts", labels.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(6)
                        .map(e -> Map.<String, Object>of("label", e.getKey(), "count", e.getValue())).toList(),
                "note", "Caption labels such as [Music] or [Applause] are left out of every speaking number."));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("words", words);
        summary.put("durationSeconds", timed ? round(duration, 0) : null);
        summary.put("speakingSeconds", timed ? round(speaking, 0) : null);
        summary.put("narrationCoveragePercent", timed && duration > 0 ? round(Math.min(100, speaking * 100 / duration), 0) : null);
        Double wpm = timed && speaking > 0 ? round(words / speaking * 60, 0) : null;
        summary.put("wordsPerMinute", wpm);
        summary.put("paceVerdict", paceVerdict(wpm));
        result.put("summary", summary);

        Map<String, Object> fillers = fillers(cues, timed, speaking);
        result.put("fillers", fillers);
        if (timed) {
            result.put("hook", hook(cues, curve, duration, title));
            result.put("silences", silences(cues));
            result.put("sections", sections(cues, curve, duration));
            if (duration >= 2 * OPENING_SECONDS) result.put("opening", opening(cues, curve, duration));
        }
        result.put("repeatedPhrases", repeatedPhrases(fullText));
        result.put("retentionAligned", timed && !curve.isEmpty() && duration > 0);
        result.put("recommendations", recommendations(result));
        return result;
    }

    // ---- metrics -------------------------------------------------------------------------

    private Map<String, Object> fillers(List<Segment> cues, boolean timed, double speakingSeconds) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<Map<String, Object>> examples = new ArrayList<>();
        for (Segment cue : cues) {
            String text = " " + normalize(cue.text()) + " ";
            for (String filler : FILLERS) {
                Matcher m = Pattern.compile("(?<=\\s)" + Pattern.quote(filler) + "(?=\\s)").matcher(text);
                int found = 0;
                while (m.find()) found++;
                if (found == 0) continue;
                counts.merge(filler, found, Integer::sum);
                // Blank out matches so "you know" is not counted again as part of a longer phrase.
                text = m.replaceAll(" ".repeat(filler.length()));
                if (examples.size() < 12) examples.add(example(cue, timed, filler));
            }
        }
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("perMinute", timed && speakingSeconds > 0 ? round(total / (speakingSeconds / 60), 1) : null);
        result.put("counts", counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(e -> Map.<String, Object>of("filler", e.getKey(), "count", e.getValue())).toList());
        result.put("examples", examples);
        result.put("note", "Auto-generated captions usually leave out \"um\", \"uh\" and \"अं\", so these counts are a minimum.");
        return result;
    }

    private Map<String, Object> hook(List<Segment> cues, List<RetentionPoint> curve, double duration, String title) {
        List<Segment> opening = cues.stream().filter(s -> s.start() < HOOK_SECONDS).toList();
        int words = opening.stream().mapToInt(s -> countWords(s.text())).sum();
        double firstWordAt = cues.get(0).start();
        Map<String, Object> hook = new LinkedHashMap<>();
        hook.put("windowSeconds", HOOK_SECONDS);
        hook.put("firstWordAtSeconds", round(firstWordAt, 1));
        hook.put("words", words);
        hook.put("text", opening.stream().map(Segment::text).collect(Collectors.joining(" ")));

        List<String> keywords = titleKeywords(title);
        hook.put("titleKeywords", keywords);
        String spokenScript = dominantScript(cues.stream().map(Segment::text).collect(Collectors.joining(" ")));
        String titleScript = dominantScript(String.join(" ", keywords));
        boolean comparable = keywords.isEmpty() || spokenScript == null || spokenScript.equals(titleScript);
        hook.put("titleCheck", comparable ? "COMPARED" : "DIFFERENT_SCRIPT");
        if (!comparable) {
            hook.put("titleCheckNote", "The title is written in " + titleScript + " script but the captions are in " + spokenScript
                    + ", so whether you say the title's words cannot be checked automatically. Listen to your first 15 seconds yourself.");
        }
        Map<String, Object> mention = null;
        outer:
        for (Segment cue : comparable ? cues : List.<Segment>of()) {
            List<String> cueWords = words(cue.text());
            for (String keyword : keywords) {
                if (cueWords.contains(keyword)) {
                    mention = Map.of("keyword", keyword, "atSeconds", round(cue.start(), 1));
                    break outer;
                }
            }
        }
        hook.put("firstTitleMention", mention);
        if (!curve.isEmpty() && duration > 0) {
            Double at30 = watchRatioAt(curve, Math.min(1, HOOK_SECONDS / duration));
            hook.put("retentionAt30sPercent", at30 == null ? null : round(at30 * 100, 1));
        }
        return hook;
    }

    private List<Map<String, Object>> silences(List<Segment> cues) {
        List<Map<String, Object>> gaps = new ArrayList<>();
        double previousEnd = 0;
        for (Segment cue : cues) {
            double gap = cue.start() - previousEnd;
            if (gap >= SILENCE_SECONDS) {
                gaps.add(Map.of("fromSeconds", round(previousEnd, 1), "toSeconds", round(cue.start(), 1), "seconds", round(gap, 1)));
            }
            previousEnd = Math.max(previousEnd, cue.end());
        }
        return gaps.stream().sorted(Comparator.comparingDouble(g -> -((Number) g.get("seconds")).doubleValue()))
                .limit(8).toList();
    }

    private List<Map<String, Object>> sections(List<Segment> cues, List<RetentionPoint> curve, double duration) {
        List<Map<String, Object>> sections = new ArrayList<>();
        if (duration <= 0) return sections;
        double size = duration / SECTIONS;
        for (int i = 0; i < SECTIONS; i++) {
            double from = i * size, to = (i + 1) * size;
            List<Segment> inside = cues.stream().filter(s -> s.start() >= from && s.start() < to).toList();
            String text = inside.stream().map(Segment::text).collect(Collectors.joining(" "));
            int words = countWords(text);
            double speaking = inside.stream().mapToDouble(s -> Math.max(0, Math.min(s.end(), to) - s.start())).sum();
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("index", i + 1);
            section.put("fromSeconds", round(from, 0));
            section.put("toSeconds", round(to, 0));
            section.put("words", words);
            section.put("wordsPerMinute", speaking > 0 ? round(words / speaking * 60, 0) : null);
            section.put("narrationPercent", round(Math.min(100, speaking * 100 / size), 0));
            section.put("fillers", countFillers(text));
            section.put("excerpt", excerpt(text, 24));
            if (!curve.isEmpty()) {
                Double start = watchRatioAt(curve, i == 0 ? 0.0 : from / duration);
                Double end = watchRatioAt(curve, to / duration);
                section.put("retentionStartPercent", start == null ? null : round(start * 100, 1));
                section.put("retentionEndPercent", end == null ? null : round(end * 100, 1));
                section.put("dropPoints", start == null || end == null ? null : round((start - end) * 100, 1));
            }
            sections.add(section);
        }
        // Mark the two steepest drops so the UI and recommendations can point at them.
        sections.stream().filter(s -> s.get("dropPoints") != null)
                .sorted(Comparator.comparingDouble(s -> -((Number) s.get("dropPoints")).doubleValue()))
                .limit(2).forEach(s -> s.put("steepestDrop", true));
        return sections;
    }

    /** The first two minutes in 15-second steps: where most viewers decide to leave. */
    private List<Map<String, Object>> opening(List<Segment> cues, List<RetentionPoint> curve, double duration) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (double from = 0; from < OPENING_SECONDS; from += OPENING_STEP) {
            double f = from, to = from + OPENING_STEP;
            String text = cues.stream().filter(s -> s.start() >= f && s.start() < to).map(Segment::text).collect(Collectors.joining(" "));
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("fromSeconds", f);
            step.put("toSeconds", to);
            step.put("words", countWords(text));
            step.put("excerpt", excerpt(text, 18));
            if (!curve.isEmpty()) {
                Double start = watchRatioAt(curve, f / duration);
                Double end = watchRatioAt(curve, to / duration);
                step.put("retentionStartPercent", start == null ? null : round(start * 100, 1));
                step.put("retentionEndPercent", end == null ? null : round(end * 100, 1));
                step.put("dropPoints", start == null || end == null ? null : round((start - end) * 100, 1));
            }
            steps.add(step);
        }
        steps.stream().filter(s -> s.get("dropPoints") != null && ((Number) s.get("dropPoints")).doubleValue() > 0)
                .max(Comparator.comparingDouble(s -> ((Number) s.get("dropPoints")).doubleValue()))
                .ifPresent(s -> s.put("steepestDrop", true));
        return steps;
    }

    private List<Map<String, Object>> repeatedPhrases(String text) {
        // Fillers are reported separately; replace them with a break marker so no phrase spans them.
        String cleaned = " " + normalize(text) + " ";
        for (String filler : FILLERS) cleaned = cleaned.replaceAll("(?<=\\s)" + Pattern.quote(filler) + "(?=\\s)", "|");
        List<String> tokens = List.of(cleaned.trim().split("\\s+"));
        Map<String, Integer> counts = new LinkedHashMap<>();
        // Up to six words, so a repeated sentence is reported whole rather than as fragments.
        for (int n = 2; n <= 6; n++) {
            for (int i = 0; i + n <= tokens.size(); i++) {
                List<String> gram = tokens.subList(i, i + n);
                if (gram.contains("|")) continue;
                long content = gram.stream().filter(w -> !STOPWORDS.contains(w)).count();
                if (content == 0 || STOPWORDS.contains(gram.get(0)) && STOPWORDS.contains(gram.get(n - 1))) continue;
                counts.merge(String.join(" ", gram), 1, Integer::sum);
            }
        }
        // Keep only the longest form: drop a phrase when a longer one containing it is just as frequent.
        List<Map.Entry<String, Integer>> frequent = counts.entrySet().stream().filter(e -> e.getValue() >= 3).toList();
        return frequent.stream()
                .filter(e -> frequent.stream().noneMatch(o -> o.getKey().length() > e.getKey().length()
                        && o.getKey().contains(e.getKey()) && o.getValue() >= e.getValue()))
                // Most frequent first; among ties prefer the more descriptive phrase.
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> -e.getValue())
                        .thenComparingLong(e -> -java.util.Arrays.stream(e.getKey().split(" ")).filter(w -> !STOPWORDS.contains(w)).count())
                        .thenComparingInt(e -> -e.getKey().length()))
                .reduce(new ArrayList<Map.Entry<String, Integer>>(), (kept, e) -> {
                    // Sliding windows over one longer repeated passage share word pairs; keep the first.
                    if (kept.size() < 8 && kept.stream().noneMatch(k -> k.getValue().equals(e.getValue())
                            && sharesWordPair(k.getKey(), e.getKey()))) kept.add(e);
                    return kept;
                }, (a, b) -> a).stream()
                .map(e -> Map.<String, Object>of("phrase", e.getKey(), "count", e.getValue()))
                .toList();
    }

    private static boolean sharesWordPair(String a, String b) {
        String[] x = a.split(" "), y = b.split(" ");
        Set<String> pairs = new java.util.HashSet<>();
        for (int i = 0; i + 1 < x.length; i++) pairs.add(x[i] + " " + x[i + 1]);
        for (int i = 0; i + 1 < y.length; i++) if (pairs.contains(y[i] + " " + y[i + 1])) return true;
        return false;
    }

    // ---- recommendations -----------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> recommendations(Map<String, Object> r) {
        List<Map<String, Object>> recs = new ArrayList<>();
        Map<String, Object> summary = (Map<String, Object>) r.get("summary");
        Double wpm = (Double) summary.get("wordsPerMinute");
        if (wpm != null && wpm < 120) recs.add(rec("PACE", "MEDIUM", "Your narration averages " + wpm.intValue() + " words per minute, which can feel slow. Tighten sentences and cut pauses inside sentences; aim for about 130–160."));
        if (wpm != null && wpm > 175) recs.add(rec("PACE", "MEDIUM", "Your narration averages " + wpm.intValue() + " words per minute, which can be hard to follow. Slow down on key lines and leave a beat after each reveal."));

        Map<String, Object> fillers = (Map<String, Object>) r.get("fillers");
        Double perMinute = (Double) fillers.get("perMinute");
        List<Map<String, Object>> counts = (List<Map<String, Object>>) fillers.get("counts");
        if (perMinute != null && perMinute >= 3 && !counts.isEmpty()) {
            recs.add(rec("FILLERS", "HIGH", "You use about " + perMinute + " filler words per minute, most often \"" + counts.get(0).get("filler")
                    + "\". Replace it with a short pause: pauses sound confident, fillers sound unsure."));
        } else if (!counts.isEmpty() && ((Number) counts.get(0).get("count")).intValue() >= 5) {
            recs.add(rec("FILLERS", "LOW", "\"" + counts.get(0).get("filler") + "\" appears " + counts.get(0).get("count") + " times. Watch for it when you record."));
        }

        Map<String, Object> hook = (Map<String, Object>) r.get("hook");
        if (hook != null) {
            double firstWord = ((Number) hook.get("firstWordAtSeconds")).doubleValue();
            if (firstWord > 8) recs.add(rec("HOOK", "HIGH", "The first spoken word comes at " + clock(firstWord) + ". Start speaking, or put a strong line on screen, within the first 3–5 seconds."));
            Map<String, Object> mention = (Map<String, Object>) hook.get("firstTitleMention");
            List<String> keywords = (List<String>) hook.get("titleKeywords");
            if (!"COMPARED".equals(hook.get("titleCheck"))) {
                // Nothing to flag: a Hindi narration of an English title cannot be matched word for word.
            } else if (mention == null && !keywords.isEmpty()) {
                recs.add(rec("HOOK", "HIGH", "You never say the title's main words (" + String.join(", ", keywords) + ") out loud. Say what the video is about, and what viewers get, in the first 15 seconds."));
            } else if (mention != null && ((Number) mention.get("atSeconds")).doubleValue() > 15) {
                recs.add(rec("HOOK", "MEDIUM", "You first say \"" + mention.get("keyword") + "\" at " + clock(((Number) mention.get("atSeconds")).doubleValue())
                        + ". Viewers decide in the first seconds; name the place or promise from the title within 15 seconds."));
            }
        }

        List<Map<String, Object>> opening = (List<Map<String, Object>>) r.get("opening");
        if (opening != null) {
            opening.stream().filter(s -> Boolean.TRUE.equals(s.get("steepestDrop")) && ((Number) s.get("dropPoints")).doubleValue() >= 8)
                    .findFirst().ifPresent(s -> {
                        String when = clock(((Number) s.get("fromSeconds")).doubleValue()) + "–" + clock(((Number) s.get("toSeconds")).doubleValue());
                        String said = String.valueOf(s.get("excerpt"));
                        recs.add(rec("OPENING", "HIGH", "The biggest early exit is " + when + ": " + s.get("dropPoints") + " points of your audience leave"
                                + (said.isBlank() ? " while nothing is said." : " while you say \"" + said + "\".")
                                + " Make this moment show the payoff of the title, or cut it."));
                    });
        }

        List<Map<String, Object>> sections = (List<Map<String, Object>>) r.get("sections");
        if (sections != null) {
            for (Map<String, Object> s : sections) {
                if (!Boolean.TRUE.equals(s.get("steepestDrop")) || ((Number) s.get("dropPoints")).doubleValue() < 3) continue;
                List<String> traits = new ArrayList<>();
                Number narration = (Number) s.get("narrationPercent");
                Number sectionWpm = (Number) s.get("wordsPerMinute");
                if (narration.doubleValue() < 30) traits.add("very little narration");
                if (sectionWpm != null && wpm != null && sectionWpm.doubleValue() < wpm * 0.8) traits.add("slower speech than your average");
                if (((Number) s.get("fillers")).intValue() >= 3) traits.add(s.get("fillers") + " filler words");
                String when = clock(((Number) s.get("fromSeconds")).doubleValue()) + "–" + clock(((Number) s.get("toSeconds")).doubleValue());
                recs.add(rec("RETENTION", "HIGH", "Viewers drop " + s.get("dropPoints") + " points during " + when
                        + (traits.isEmpty() ? "." : ", a stretch with " + String.join(" and ", traits) + ".")
                        + " Rewatch it: cut slow setup, add a reason to keep watching, or move a payoff earlier."));
            }
        }

        List<Map<String, Object>> silences = (List<Map<String, Object>>) r.get("silences");
        if (silences != null && !silences.isEmpty() && ((Number) silences.get(0).get("seconds")).doubleValue() >= 20) {
            Map<String, Object> g = silences.get(0);
            recs.add(rec("SILENCE", "LOW", "There is a " + ((Number) g.get("seconds")).intValue() + "-second stretch without narration at "
                    + clock(((Number) g.get("fromSeconds")).doubleValue()) + ". That is fine for strong visuals; otherwise add a line of context or music change."));
        }

        List<Map<String, Object>> phrases = (List<Map<String, Object>>) r.get("repeatedPhrases");
        if (!phrases.isEmpty() && ((Number) phrases.get(0).get("count")).intValue() >= 5) {
            recs.add(rec("VARIETY", "LOW", "\"" + phrases.get(0).get("phrase") + "\" is said " + phrases.get(0).get("count")
                    + " times. Swap repeated descriptions for specific details: what it sounds, smells or costs."));
        }
        if (recs.isEmpty()) recs.add(rec("OVERALL", "LOW", "No major speaking issues found in the transcript. Compare this video with your next one to see whether the numbers move."));
        return recs;
    }

    // ---- helpers -------------------------------------------------------------------------

    private Map<String, Object> rec(String area, String priority, String text) {
        return Map.of("area", area, "priority", priority, "recommendation", text);
    }

    private Map<String, Object> example(Segment cue, boolean timed, String filler) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("filler", filler);
        e.put("atSeconds", timed ? round(cue.start(), 1) : null);
        e.put("text", excerpt(cue.text(), 18));
        return e;
    }

    private int countFillers(String text) {
        String padded = " " + normalize(text) + " ";
        int total = 0;
        for (String filler : FILLERS) {
            Matcher m = Pattern.compile("(?<=\\s)" + Pattern.quote(filler) + "(?=\\s)").matcher(padded);
            while (m.find()) total++;
            padded = m.replaceAll(" ".repeat(filler.length()));
        }
        return total;
    }

    private List<String> titleKeywords(String title) {
        if (title == null) return List.of();
        return words(title).stream().filter(w -> w.length() >= 4 && !STOPWORDS.contains(w) && !w.matches("\\d+"))
                .distinct().limit(5).toList();
    }

    /** "Devanagari", "Latin", or null when neither has letters. */
    static String dominantScript(String text) {
        long dev = DEVANAGARI.matcher(text).results().count();
        long lat = LATIN.matcher(text).results().count();
        if (dev == 0 && lat == 0) return null;
        return dev > lat ? "Devanagari" : "Latin";
    }

    static Double watchRatioAt(List<RetentionPoint> curve, double ratio) {
        RetentionPoint best = null;
        for (RetentionPoint p : curve) {
            if (best == null || Math.abs(p.elapsedRatio() - ratio) < Math.abs(best.elapsedRatio() - ratio)) best = p;
        }
        return best == null ? null : best.watchRatio();
    }

    private static String normalize(String text) {
        return String.join(" ", words(text));
    }

    private static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
        while (m.find()) out.add(m.group());
        return out;
    }

    private static int countWords(String text) {
        return words(text).size();
    }

    private static String excerpt(String text, int maxWords) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length <= maxWords) return text.trim();
        return String.join(" ", java.util.Arrays.copyOf(parts, maxWords)) + " …";
    }

    private static String paceVerdict(Double wpm) {
        if (wpm == null) return null;
        if (wpm < 120) return "SLOW";
        if (wpm > 175) return "FAST";
        return "COMFORTABLE";
    }

    static String clock(double seconds) {
        long s = Math.round(seconds);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private static double round(double value, int places) {
        double scale = Math.pow(10, places);
        return Math.round(value * scale) / scale;
    }
}
