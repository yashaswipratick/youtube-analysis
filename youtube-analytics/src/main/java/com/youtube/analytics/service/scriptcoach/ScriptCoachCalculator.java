package com.youtube.analytics.service.scriptcoach;

import com.youtube.analytics.service.speaking.SpeechAnalyzer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure logic for step 6: turn an idea into a VlogScript episode skeleton, and check a written
 * script against how you actually speak (your pace and fillers from Speaking Coach history).
 */
public class ScriptCoachCalculator {

    public static final double DEFAULT_WPM = 150.0;
    static final double HOOK_SECONDS = 15.0;
    static final int LONG_SENTENCE_WORDS = 25;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}']+");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?।\\n]+");
    /** Openings that spend the first seconds on a greeting instead of the promise. */
    private static final Pattern GREETING = Pattern.compile(
            "^\\W*(hi|hello|hey|namaste|namaskar|welcome( back)?|what'?s up|नमस्ते|नमस्कार|हेलो|हाय)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** What the speaking history says about you: pace, the filler to watch and your best opening. */
    public record SpeakingProfile(Double wordsPerMinute, String focusArea, String focus,
                                  String bestOpeningTitle, Double bestOpeningRetention, Double bestOpeningFirstWord) {
        public static SpeakingProfile none() {
            return new SpeakingProfile(null, null, null, null, null, null);
        }
    }

    /** Builds the profile from Speaking Coach snapshots (any order). */
    public SpeakingProfile profile(List<Map<String, Object>> speakingSnapshots) {
        if (speakingSnapshots == null || speakingSnapshots.isEmpty()) return SpeakingProfile.none();
        List<Map<String, Object>> byDate = new ArrayList<>(speakingSnapshots);
        byDate.sort(Comparator.comparing(s -> Objects.toString(s.getOrDefault("publishedOn", s.get("analyzedOn")), "")));
        List<Map<String, Object>> recent = byDate.subList(Math.max(0, byDate.size() - 3), byDate.size());
        Double wpm = average(recent, "wordsPerMinute");
        Map<String, Object> latest = byDate.get(byDate.size() - 1);
        Map<String, Object> best = byDate.stream().filter(s -> num(s.get("retentionAt30sPercent")) != null)
                .max(Comparator.comparing(s -> num(s.get("retentionAt30sPercent")))).orElse(null);
        return new SpeakingProfile(wpm, str(latest.get("focusArea")), str(latest.get("focus")),
                best == null ? null : str(best.get("title")),
                best == null ? null : num(best.get("retentionAt30sPercent")),
                best == null ? null : num(best.get("firstWordAtSeconds")));
    }

    /** A five-act episode skeleton for the idea, with notes taken from your own numbers. */
    public Map<String, Object> draftEpisode(String idea, String topic, String evidence, SpeakingProfile profile) {
        String title = episodeTitle(idea);
        double wpm = profile.wordsPerMinute() == null ? DEFAULT_WPM : profile.wordsPerMinute();
        int hookWords = (int) Math.floor(wpm * HOOK_SECONDS / 60.0);

        StringBuilder hookNotes = new StringBuilder("Say what this video gives the viewer in the first 15 seconds: at your pace that is about ")
                .append(hookWords).append(" words. Start talking in the first 3 seconds; no greeting first.");
        if (profile.bestOpeningTitle() != null && profile.bestOpeningRetention() != null) {
            hookNotes.append(" Your best opening so far is \"").append(profile.bestOpeningTitle()).append("\": ")
                    .append(fmt(profile.bestOpeningRetention())).append("% still watching at 0:30");
            if (profile.bestOpeningFirstWord() != null) hookNotes.append(", first word at ").append(fmt(profile.bestOpeningFirstWord())).append("s");
            hookNotes.append(". Open the same way.");
        }
        if (profile.focus() != null) hookNotes.append(" Speaking focus: ").append(profile.focus());

        List<Map<String, Object>> sections = new ArrayList<>();
        sections.add(section("Opening / Hook", "On-camera", "0:00–0:15", hookNotes.toString()));
        sections.add(section("Promise and setup", "Voice-over", "0:15–0:45",
                "Why this place or plan, and what is at stake. One reason to stay to the end."));
        sections.add(section("Act 1: getting there", "On-camera", "", "First real moment on location. Show, then say."));
        sections.add(section("Act 2: the main experience", "Voice-over", "", "The core of the idea. Keep facts you checked; cut repeats."));
        sections.add(section("Act 3: the twist or problem", "On-camera", "", "Something that did not go to plan, or a surprise. This keeps the middle alive."));
        sections.add(section("Payoff", "Voice-over", "", "Deliver what the opening promised, clearly."));
        sections.add(section("Ending and next video", "On-camera", "", "One line of takeaway, then point to the next video. No long goodbye."));

        Map<String, Object> episode = new LinkedHashMap<>();
        episode.put("id", "episode-" + UUID.randomUUID().toString().substring(0, 8));
        episode.put("title", title);
        episode.put("sections", sections);
        StringBuilder origin = new StringBuilder("From the Idea finder: ").append(idea == null ? "" : idea.trim());
        if (topic != null && !topic.isBlank()) origin.append(" (topic: ").append(topic.trim()).append(")");
        if (evidence != null && !evidence.isBlank()) origin.append(". Why: ").append(evidence.trim());
        episode.put("notes", origin.toString());
        return episode;
    }

    /** Checks each section of a written script: length at your pace, fillers, long sentences, the opening. */
    public Map<String, Object> check(List<Map<String, Object>> sections, SpeakingProfile profile) {
        double wpm = profile.wordsPerMinute() == null ? DEFAULT_WPM : profile.wordsPerMinute();
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> fillerTotals = new LinkedHashMap<>();
        int totalWords = 0;
        Map<String, Object> hook = null;
        String hookText = "";
        for (Map<String, Object> s : sections == null ? List.<Map<String, Object>>of() : sections) {
            String text = Objects.toString(s.get("script"), "");
            int words = countWords(text);
            Map<String, Integer> fillers = fillers(text);
            fillers.forEach((k, v) -> fillerTotals.merge(k, v, Integer::sum));
            List<String> longSentences = longSentences(text);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.get("id"));
            row.put("title", Objects.toString(s.get("title"), "Section"));
            row.put("type", Objects.toString(s.get("type"), ""));
            row.put("words", words);
            row.put("seconds", round(words * 60.0 / wpm));
            row.put("fillers", fillers);
            row.put("longSentences", longSentences);
            rows.add(row);
            totalWords += words;
            if (hook == null && words > 0) { hook = row; hookText = text; }
        }

        List<Map<String, Object>> recs = new ArrayList<>();
        if (totalWords == 0) {
            recs.add(rec("SCRIPT", "HIGH", "This episode has no script text yet.", "Write the opening first: the hook decides whether anyone sees the rest."));
        }
        Map<String, Object> opening = new LinkedHashMap<>();
        if (hook != null) {
            double seconds = (double) hook.get("seconds");
            boolean greeting = GREETING.matcher(hookText.strip()).find();
            opening.put("section", hook.get("title"));
            opening.put("seconds", seconds);
            opening.put("startsWithGreeting", greeting);
            opening.put("firstLine", firstSentence(hookText));
            if (seconds > HOOK_SECONDS * 2) {
                recs.add(rec("OPENING", "HIGH", "The opening takes about " + fmt(seconds) + " seconds to say at your pace.",
                        "Cut it to " + (int) (wpm * HOOK_SECONDS / 60) + " words or fewer so the promise lands in the first 15 seconds."));
            } else if (seconds > HOOK_SECONDS) {
                recs.add(rec("OPENING", "MEDIUM", "The opening runs about " + fmt(seconds) + " seconds.",
                        "Move the main promise into the first sentence."));
            }
            if (greeting) {
                recs.add(rec("OPENING", "HIGH", "The script opens with a greeting.",
                        "Start with the most interesting thing instead; say hello after the hook, or not at all."));
            }
        }
        List<Map.Entry<String, Integer>> topFillers = fillerTotals.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).toList();
        if (!topFillers.isEmpty()) {
            String listed = String.join(", ", topFillers.stream().limit(3)
                    .map(e -> "\"" + e.getKey() + "\" ×" + e.getValue()).toList());
            recs.add(rec("FILLERS", "FILLERS".equals(profile.focusArea()) ? "HIGH" : "MEDIUM",
                    "Filler words are written into the script: " + listed + ".",
                    "Remove them from the page; you will add enough naturally when you speak."));
        }
        long longCount = rows.stream().mapToLong(r -> ((List<?>) r.get("longSentences")).size()).sum();
        if (longCount > 0) {
            recs.add(rec("PACE", "PACE".equals(profile.focusArea()) ? "HIGH" : "LOW",
                    longCount + " sentence" + (longCount == 1 ? " is" : "s are") + " longer than " + LONG_SENTENCE_WORDS + " words.",
                    "Split them; short sentences are easier to say on camera and easier to follow."));
        }
        if (profile.focus() != null && recs.stream().noneMatch(r -> Objects.equals(r.get("area"), profile.focusArea()))) {
            recs.add(rec(profile.focusArea() == null ? "SPEAKING" : profile.focusArea(), "LOW",
                    "Your current speaking focus from Speaking Coach.", profile.focus()));
        }

        List<String> order = List.of("HIGH", "MEDIUM", "LOW");
        recs.sort(Comparator.comparingInt(r -> order.indexOf(Objects.toString(r.get("priority"), "LOW"))));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("words", totalWords);
        summary.put("estimatedSeconds", round(totalWords * 60.0 / wpm));
        summary.put("wordsPerMinute", round(wpm));
        summary.put("paceFromHistory", profile.wordsPerMinute() != null);
        summary.put("fillers", fillerTotals.values().stream().mapToInt(Integer::intValue).sum());
        summary.put("longSentences", longCount);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("opening", opening.isEmpty() ? null : opening);
        out.put("sections", rows);
        out.put("topFillers", topFillers.stream().limit(5).map(e -> Map.<String, Object>of("filler", e.getKey(), "count", e.getValue())).toList());
        out.put("recommendations", recs);
        return out;
    }

    private static final Pattern VERSION_OF = Pattern.compile("^Make your own version of \"(.+)\"$");
    private static final Pattern ANSWERS_SEARCH = Pattern.compile("^A video that answers the search \"(.+)\"$");
    private static final Pattern FOLLOW_UP = Pattern.compile("^A follow-up to \"(.+?)\".*$");

    /** A working title from the idea's wording; the full idea stays in the episode notes. */
    static String episodeTitle(String idea) {
        String s = idea == null ? "" : idea.trim();
        if (s.isEmpty()) return "New video";
        Matcher m;
        if ((m = VERSION_OF.matcher(s)).matches()) return m.group(1);
        if ((m = ANSWERS_SEARCH.matcher(s)).matches()) return Character.toUpperCase(m.group(1).charAt(0)) + m.group(1).substring(1);
        if ((m = FOLLOW_UP.matcher(s)).matches()) return m.group(1) + ": part 2";
        return s.length() > 100 ? s.substring(0, 100).strip() + "…" : s;
    }

    static int countWords(String text) {
        Matcher m = WORD.matcher(text == null ? "" : text);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    static Map<String, Integer> fillers(String text) {
        String padded = " " + (text == null ? "" : text).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}']+", " ") + " ";
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String filler : SpeechAnalyzer.FILLERS) {
            Matcher m = Pattern.compile("(?<=\\s)" + Pattern.quote(filler) + "(?=\\s)").matcher(padded);
            int n = 0;
            while (m.find()) n++;
            if (n > 0) {
                counts.put(filler, n);
                padded = m.replaceAll("|");
            }
        }
        return counts;
    }

    private static List<String> longSentences(String text) {
        List<String> out = new ArrayList<>();
        for (String sentence : SENTENCE_END.split(text == null ? "" : text)) {
            if (countWords(sentence) > LONG_SENTENCE_WORDS) out.add(sentence.strip());
        }
        return out;
    }

    private static String firstSentence(String text) {
        for (String sentence : SENTENCE_END.split(text == null ? "" : text)) {
            if (!sentence.isBlank()) return sentence.strip();
        }
        return "";
    }

    private static Map<String, Object> section(String title, String type, String timing, String notes) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", "section-" + UUID.randomUUID().toString().substring(0, 8));
        s.put("title", title);
        s.put("type", type);
        s.put("timing", timing);
        s.put("script", "");
        s.put("notes", notes);
        return s;
    }

    private static Map<String, Object> rec(String area, String priority, String finding, String action) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("area", area);
        r.put("priority", priority);
        r.put("finding", finding);
        r.put("action", action);
        return r;
    }

    private static Double average(List<Map<String, Object>> rows, String key) {
        double sum = 0;
        int n = 0;
        for (Map<String, Object> r : rows) {
            Double v = num(r.get(key));
            if (v != null) { sum += v; n++; }
        }
        return n == 0 ? null : round(sum / n);
    }

    private static Double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(round(v));
    }
}
