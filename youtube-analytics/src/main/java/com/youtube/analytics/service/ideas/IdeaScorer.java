package com.youtube.analytics.service.ideas;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure scoring for the Idea finder: outlier detection, coverage against the creator's own
 * titles, title patterns, and a ranked idea list. No API calls, so it is unit-testable.
 */
public class IdeaScorer {

    /** A public video found by search, with its channel's subscriber count when public. */
    public record Candidate(String videoId, String title, String channelId, String channelTitle,
                            long views, LocalDate publishedAt, long durationSeconds, Long channelSubscribers) { }

    /** One of the creator's own videos that gained subscribers. */
    public record OwnWinner(String videoId, String title, long subscribersGained, long views) { }

    /** Views at least this many times the channel's subscriber count mark an outlier. */
    static final double OUTLIER_MULTIPLE = 2.0;
    private static final long SUBSCRIBER_FLOOR = 1_000;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
    private static final Set<String> STOPWORDS = Set.of(
            "the", "and", "for", "with", "this", "that", "from", "you", "your", "our", "are", "was", "were", "how",
            "what", "why", "who", "when", "where", "which", "into", "out", "all", "any", "can", "not", "but", "its",
            "his", "her", "their", "they", "has", "have", "had", "will", "just", "about", "over", "under", "more",
            "most", "very", "than", "then", "also", "here", "there", "one", "two", "get", "got", "vlog", "video",
            "videos", "full", "part", "episode", "ep", "new", "hindi", "english", "kannada", "tamil", "telugu",
            "malayalam", "india", "indian", "travel", "trip", "tour", "shorts", "short", "best", "top", "places",
            "place", "visit", "guide", "day", "days");
    // Ordered for display; each entry is a pattern seen in titles that tend to get clicked.
    private static final Map<String, Pattern> TITLE_PATTERNS = new LinkedHashMap<>();
    static {
        TITLE_PATTERNS.put("Numbered list (\"7 places…\")", Pattern.compile("\\b\\d{1,2}\\s+(places|things|spots|reasons|ways|mistakes|tips|hidden|best|must|foods?|dishes|cafes|stays|homestays|waterfalls|beaches|treks)\\b"));
        TITLE_PATTERNS.put("Cost or budget", Pattern.compile("budget|cost|₹|\\brs\\.?\\s?\\d|rupees|cheap|price|under\\s+\\d|expense"));
        TITLE_PATTERNS.put("Itinerary or duration", Pattern.compile("\\b\\d+\\s*(day|days|night|nights|hours?)\\b|itinerary|plan\\b|weekend"));
        TITLE_PATTERNS.put("Question", Pattern.compile("\\?|^(how|why|what|is|are|should|can|which|where)\\b"));
        TITLE_PATTERNS.put("Hidden or offbeat", Pattern.compile("hidden|secret|offbeat|unexplored|unknown|untouched|nobody|no one"));
        TITLE_PATTERNS.put("Personal experience", Pattern.compile("first time|i tried|we tried|i stayed|we stayed|my experience|i spent|we spent|alone|solo"));
        TITLE_PATTERNS.put("Comparison", Pattern.compile("\\bvs\\.?\\b|versus|better than|or\\s+\\w+\\?"));
        TITLE_PATTERNS.put("Superlative", Pattern.compile("\\b(best|most|top|ultimate|cheapest|biggest|craziest|worst)\\b"));
        TITLE_PATTERNS.put("Complete guide", Pattern.compile("guide|how to|complete|everything|all you need|explained"));
        TITLE_PATTERNS.put("Day in my life or routine", Pattern.compile("day in (the|my) life|daily routine|my routine|a day with|24 hours|week in (the|my) life|morning routine|night routine"));
        TITLE_PATTERNS.put("Family or friends", Pattern.compile("\\b(mom|mother|maa|mummy|dad|father|papa|parents|wife|husband|family|friends?|bhai|brother|sister|didi|kids?|son|daughter)\\b"));
        TITLE_PATTERNS.put("Emotion or surprise", Pattern.compile("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]|!|surprise|shock|chaos|crying|emotional|finally|unexpected|crazy|disaster"));
        TITLE_PATTERNS.put("Life milestone or change", Pattern.compile("\\b(first|quit|started|bought|moved|new (house|home|car|job)|left my|shifted|journey|story)\\b"));
        TITLE_PATTERNS.put("Hinglish phrase", Pattern.compile("\\b(ka|ki|ke|kya|kyu|kaise|mein|hai|nahi|bhi|kar|gaya|diya|sochenge|log)\\b"));
        TITLE_PATTERNS.put("Season or timing", Pattern.compile("monsoon|winter|summer|rain|rainy|december|christmas|new year|diwali|season"));
    }

    // ---- outliers --------------------------------------------------------------------------

    public List<Map<String, Object>> outliers(List<Candidate> candidates, LocalDate today, List<String> ownTitles, Set<String> topicWords) {
        List<Set<String>> own = ownTitles.stream().map(this::keywords).toList();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Candidate c : candidates) {
            long ageDays = Math.max(1, ChronoUnit.DAYS.between(c.publishedAt(), today));
            Double multiple = c.channelSubscribers() == null ? null
                    : round(c.views() / (double) Math.max(SUBSCRIBER_FLOOR, c.channelSubscribers()), 1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("videoId", c.videoId());
            row.put("title", c.title());
            row.put("channelTitle", c.channelTitle());
            row.put("views", c.views());
            row.put("channelSubscribers", c.channelSubscribers());
            row.put("viewsToSubscribers", multiple);
            row.put("viewsPerDay", round(c.views() / (double) ageDays, 0));
            row.put("publishedAt", c.publishedAt().toString());
            row.put("durationSeconds", c.durationSeconds());
            row.put("outlier", multiple != null && multiple >= OUTLIER_MULTIPLE);
            String match = coveredBy(c.title(), ownTitles, own, topicWords);
            row.put("coveredByYou", match != null);
            row.put("yourMatchingTitle", match);
            rows.add(row);
        }
        // Outliers first by multiple; then the rest by views per day.
        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> Boolean.TRUE.equals(r.get("outlier")) ? 0 : 1)
                .thenComparingDouble(r -> Boolean.TRUE.equals(r.get("outlier")) ? -(Double) r.get("viewsToSubscribers") : 0)
                .thenComparingDouble(r -> -(Double) r.get("viewsPerDay")));
        return rows;
    }

    /**
     * Returns the creator's title that already covers this idea, or null. Topic words (such as
     * the searched place) are ignored, since every result shares them.
     */
    public String coveredBy(String title, List<String> ownTitles, List<Set<String>> ownKeywords, Set<String> topicWords) {
        Set<String> words = keywords(title);
        words.removeAll(topicWords);
        if (words.isEmpty()) return null;
        int needed = words.size() <= 2 ? 1 : 2;
        for (int i = 0; i < ownKeywords.size(); i++) {
            Set<String> shared = new LinkedHashSet<>(ownKeywords.get(i));
            shared.removeAll(topicWords);
            shared.retainAll(words);
            if (shared.size() >= needed) return ownTitles.get(i);
        }
        return null;
    }

    // ---- title patterns --------------------------------------------------------------------

    public List<Map<String, Object>> titlePatterns(List<String> winnerTitles, List<String> ownTitles) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, Pattern> p : TITLE_PATTERNS.entrySet()) {
            double winners = share(winnerTitles, p.getValue());
            double yours = share(ownTitles, p.getValue());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pattern", p.getKey());
            row.put("winnersPercent", round(winners, 0));
            row.put("yoursPercent", ownTitles.isEmpty() ? null : round(yours, 0));
            row.put("example", winnerTitles.stream().filter(t -> p.getValue().matcher(t.toLowerCase(Locale.ROOT)).find()).findFirst().orElse(null));
            row.put("underused", !ownTitles.isEmpty() && winners >= 20 && winners - yours >= 20);
            rows.add(row);
        }
        rows.sort(Comparator.comparingDouble(r -> -((Number) r.get("winnersPercent")).doubleValue()));
        return rows;
    }

    // ---- ideas -----------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> ideas(List<Map<String, Object>> outliers, List<String> suggestions, List<String> ownTitles,
                                           Set<String> topicWords, List<OwnWinner> ownWinners, String topic) {
        List<Map<String, Object>> ideas = new ArrayList<>();
        List<Set<String>> own = ownTitles.stream().map(this::keywords).toList();

        outliers.stream()
                .filter(o -> Boolean.TRUE.equals(o.get("outlier")) && !Boolean.TRUE.equals(o.get("coveredByYou")))
                .limit(6)
                .forEach(o -> {
                    double multiple = (Double) o.get("viewsToSubscribers");
                    // Log scale keeps 10× and 20× outliers apart instead of both hitting a cap.
                    ideas.add(idea("PROVEN_IN_NICHE", Math.min(98, 60 + 25 * Math.log10(multiple)),
                            "Make your own version of \"" + o.get("title") + "\"",
                            String.format(Locale.ROOT, "%,d views on a channel with %,d subscribers (%.1f× its size). You have no video on this yet.",
                                    (Long) o.get("views"), (Long) o.get("channelSubscribers"), multiple),
                            (String) o.get("videoId")));
                });

        int position = 0;
        for (String suggestion : suggestions) {
            position++;
            if (coveredBy(suggestion, ownTitles, own, topicWords) != null) continue;
            // Skip a suggestion that is only the topic itself; "coorg places to visit" stays.
            if (rawWords(suggestion).stream().allMatch(w -> topicWords.contains(stem(w)))) continue;
            ideas.add(idea("SEARCH_DEMAND", Math.max(30, 58 - position * 2),
                    "A video that answers the search \"" + suggestion + "\"",
                    "YouTube suggests this search for \"" + topic + "\" (suggestion #" + position + "), and none of your titles cover it.",
                    null));
            if (ideas.stream().filter(i -> "SEARCH_DEMAND".equals(i.get("type"))).count() >= 6) break;
        }

        ownWinners.stream().filter(w -> w.subscribersGained() > 0).limit(3).forEach(w ->
                ideas.add(idea("FOLLOW_UP", 55 + Math.min(30, w.subscribersGained() / 5.0),
                        "A follow-up to \"" + w.title() + "\": the next part, a deeper dive, or what people asked about in its comments",
                        String.format(Locale.ROOT, "It brought you %,d subscribers in the last 12 months, one of your best.", w.subscribersGained()),
                        w.videoId())));

        ideas.sort(Comparator.comparingDouble(i -> -((Number) i.get("score")).doubleValue()));
        return ideas;
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Map<String, Object> idea(String type, double score, String idea, String evidence, String videoId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("score", round(score, 0));
        m.put("idea", idea);
        m.put("evidence", evidence);
        m.put("referenceVideoId", videoId);
        return m;
    }

    public Set<String> keywords(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = WORD.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String w = m.group();
            if (w.length() >= 3 && !STOPWORDS.contains(w) && !w.matches("\\d+")) out.add(stem(w));
        }
        return out;
    }

    private static List<String> rawWords(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
        while (m.find()) out.add(m.group());
        return out;
    }

    /** Very light plural folding so "waterfalls" matches "waterfall". */
    private static String stem(String w) {
        if (w.length() > 4 && w.endsWith("ies")) return w.substring(0, w.length() - 3) + "y";
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) return w.substring(0, w.length() - 1);
        return w;
    }

    private static double share(List<String> titles, Pattern pattern) {
        if (titles.isEmpty()) return 0;
        long hits = titles.stream().filter(t -> pattern.matcher(t.toLowerCase(Locale.ROOT)).find()).count();
        return hits * 100.0 / titles.size();
    }

    private static double round(double value, int places) {
        double scale = Math.pow(10, places);
        return Math.round(value * scale) / scale;
    }
}
