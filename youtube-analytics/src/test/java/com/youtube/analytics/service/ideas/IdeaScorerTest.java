package com.youtube.analytics.service.ideas;

import com.youtube.analytics.service.ideas.IdeaScorer.Candidate;
import com.youtube.analytics.service.ideas.IdeaScorer.OwnWinner;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class IdeaScorerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private final IdeaScorer scorer = new IdeaScorer();
    private final Set<String> topic = scorer.keywords("Coorg");

    private static Candidate video(String id, String title, long views, Long subscribers, int ageDays) {
        return new Candidate(id, title, "ch-" + id, "Channel " + id, views, TODAY.minusDays(ageDays), 600, subscribers);
    }

    @Test
    void ranksOutliersByViewsToSubscribersAndFloorsTinyChannels() {
        List<Map<String, Object>> rows = scorer.outliers(List.of(
                video("a", "Coorg coffee estate homestay tour", 50_000, 500_000L, 100),     // 0.1x: not an outlier
                video("b", "Abbey Falls in monsoon", 90_000, 10_000L, 30),                  // 9x
                video("c", "Coorg on a budget: 3 days for ₹5000", 40_000, 200L, 60),         // floored to 1,000 -> 40x
                video("d", "Hidden waterfalls of Coorg", 30_000, null, 10)),                 // hidden subscribers
                TODAY, List.of(), topic);

        assertThat(rows).extracting(r -> r.get("videoId")).containsExactly("c", "b", "d", "a");
        assertThat(rows.get(0)).containsEntry("viewsToSubscribers", 40.0).containsEntry("outlier", true);
        assertThat(rows.get(2)).containsEntry("viewsToSubscribers", null).containsEntry("outlier", false)
                .containsEntry("viewsPerDay", 3_000.0);
    }

    @Test
    void coverageIgnoresTopicWordsAndMatchesPlurals() {
        List<String> mine = List.of("Coorg Vlog Ep 1 | Abbey Falls & Raja's Seat", "Coorg coffee estate stay");
        List<Set<String>> mineKeywords = mine.stream().map(scorer::keywords).toList();

        // Shares "abbey" and "fall(s)" with my first title.
        assertThat(scorer.coveredBy("Abbey Falls in monsoon", mine, mineKeywords, topic)).isEqualTo(mine.get(0));
        // Only the topic word "coorg" is shared: not covered.
        assertThat(scorer.coveredBy("Coorg street food trail", mine, mineKeywords, topic)).isNull();
    }

    @Test
    void titlePatternsFlagWhatWinnersUseAndYouDoNot() {
        List<String> winners = List.of("Coorg on a budget ₹5000", "7 places to visit in Coorg", "Coorg 3 day itinerary",
                "Is Coorg worth it?", "Cheapest homestay in Coorg");
        List<String> mine = List.of("Coorg vlog part 1", "Coorg vlog part 2", "Madikeri fort");
        List<Map<String, Object>> patterns = scorer.titlePatterns(winners, mine);

        Map<String, Object> budget = patterns.stream().filter(p -> String.valueOf(p.get("pattern")).startsWith("Cost")).findFirst().orElseThrow();
        assertThat(budget).containsEntry("winnersPercent", 40.0).containsEntry("yoursPercent", 0.0).containsEntry("underused", true);
        assertThat(String.valueOf(budget.get("example"))).contains("₹5000");
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildsRankedIdeasFromOutliersSearchDemandAndFollowUps() {
        List<String> mine = List.of("Abbey Falls Coorg");
        List<Map<String, Object>> outliers = scorer.outliers(List.of(
                video("b", "Abbey Falls in monsoon", 90_000, 10_000L, 30),        // covered by my title -> skipped
                video("c", "Coorg on a budget for 3 days", 40_000, 2_000L, 60)),  // 20x, uncovered
                TODAY, mine, topic);
        List<Map<String, Object>> ideas = scorer.ideas(outliers,
                List.of("coorg", "coorg abbey falls", "coorg homestay", "coorg in december"),
                mine, topic, List.of(new OwnWinner("w1", "Raja's Seat sunrise", 40, 3_000)), "Coorg");

        assertThat(ideas).extracting(i -> i.get("type")).contains("PROVEN_IN_NICHE", "SEARCH_DEMAND", "FOLLOW_UP");
        assertThat(ideas.get(0)).containsEntry("type", "PROVEN_IN_NICHE");
        assertThat(String.valueOf(ideas.get(0).get("idea"))).contains("Coorg on a budget");
        // "coorg" alone has nothing beyond the topic, and "abbey falls" is already covered.
        assertThat(ideas).noneMatch(i -> String.valueOf(i.get("idea")).contains("\"coorg\""));
        assertThat(ideas).noneMatch(i -> String.valueOf(i.get("idea")).contains("abbey falls"));
        assertThat(ideas).anyMatch(i -> String.valueOf(i.get("idea")).contains("coorg homestay"));
        assertThat(ideas).noneMatch(i -> String.valueOf(i.get("idea")).contains("Abbey Falls in monsoon"));
    }

    @Test
    void keepsDevanagariWordsWhole() {
        assertThat(scorer.keywords("कूर्ग की सबसे सुंदर जगह")).contains("कूर्ग", "सुंदर").doesNotContain("स", "द");
    }

    @Test
    void recognisesVlogTitlePatterns() {
        List<String> winners = List.of("Drove 60 Kms Just For This Special Idli With Mom! 🚗❤️",
                "A day in my life as a software engineer", "Why I quit my job | Log Kya Sochenge?");
        List<Map<String, Object>> patterns = scorer.titlePatterns(winners, List.of("Coorg trip part 1"));
        java.util.function.Function<String, Map<String, Object>> find = name -> patterns.stream()
                .filter(p -> String.valueOf(p.get("pattern")).startsWith(name)).findFirst().orElseThrow();
        assertThat(find.apply("Family").get("winnersPercent")).isEqualTo(33.0);
        assertThat(find.apply("Day in my life").get("winnersPercent")).isEqualTo(33.0);
        assertThat(find.apply("Emotion").get("winnersPercent")).isEqualTo(33.0);
        assertThat(find.apply("Hinglish").get("winnersPercent")).isEqualTo(33.0);
        assertThat(find.apply("Life milestone").get("winnersPercent")).isEqualTo(33.0);
    }
}
