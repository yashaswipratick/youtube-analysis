package com.youtube.analytics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.youtube.analytics.model.YouTubeReachReportResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.BufferedReader;
import java.io.StringReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;

/** Reads the asynchronous YouTube Reporting API reach report used for impressions and CTR. */
@Slf4j
@Service
@RequiredArgsConstructor
public class YouTubeReachReportingService {

    private static final String BASE_URL = "https://youtubereporting.googleapis.com/v1";
    private static final String REPORT_TYPE_ID = "channel_reach_basic_a1";
    private static final String IMPRESSIONS_COLUMN = "video_thumbnail_impressions";
    private static final String CTR_COLUMN = "video_thumbnail_impressions_ctr";
    private static final String DATE_COLUMN = "date";
    private static final String VIDEO_ID_COLUMN = "video_id";
    private static final int MAX_REPORT_PAGES = 20;

    private final WebClient youTubeWebClient;
    private final ObjectMapper objectMapper;

    public YouTubeReachReportResult getVideoReach(String videoId, String startDate, String endDate) {
        return getVideoReachForRanges(Map.of(videoId, new DateRange(
                LocalDate.parse(startDate), LocalDate.parse(endDate))))
                .getOrDefault(videoId, YouTubeReachReportResult.unavailable());
    }

    /**
     * Fetches the reach CSVs once and calculates impressions/CTR for each video's own date window.
     * This is used by the recent-video benchmark to avoid creating/report-fetching a separate
     * Reporting API job for every video.
     */
    public Map<String, YouTubeReachReportResult> getVideoReachForRanges(Map<String, DateRange> ranges) {
        if (ranges == null || ranges.isEmpty()) return Collections.emptyMap();
        String jobId = findOrCreateJob();
        if (jobId == null) {
            log.info("REACH_UNAVAILABLE | reason=no reporting job could be found or created");
            return unavailableFor(ranges.keySet());
        }

        LocalDate requestedStart = ranges.values().stream().map(DateRange::startDate).min(LocalDate::compareTo).orElseThrow();
        LocalDate requestedEnd = ranges.values().stream().map(DateRange::endDate).max(LocalDate::compareTo).orElseThrow();
        List<JsonNode> reports = listReports(jobId, requestedStart);
        if (reports == null) {
            log.info("REACH_UNAVAILABLE | job={} | reason=listing reports failed", jobId);
            return unavailableFor(ranges.keySet());
        }
        Map<String, ReachAggregation> totals = new LinkedHashMap<>();

        for (JsonNode report : reports) {
            LocalDate reportStart = parseDate(report.path("startTime").asText(null));
            LocalDate reportEnd = parseDate(report.path("endTime").asText(null));
            if (reportStart == null || reportEnd == null || reportEnd.isBefore(requestedStart)
                    || reportStart.isAfter(requestedEnd)) {
                continue;
            }

            String downloadUrl = report.path("downloadUrl").asText(null);
            if (downloadUrl == null || downloadUrl.isBlank()) {
                continue;
            }

            String csv = downloadReport(downloadUrl);
            if (csv == null || csv.isBlank()) {
                continue;
            }

            for (Map.Entry<String, DateRange> videoRange : ranges.entrySet()) {
                DateRange range = videoRange.getValue();
                if (reportEnd.isBefore(range.startDate()) || reportStart.isAfter(range.endDate())) continue;
                ReachAggregation aggregation = parseCsv(
                        csv, videoRange.getKey(), range.startDate(), range.endDate());
                if (aggregation.rowCount > 0) {
                    totals.merge(videoRange.getKey(), aggregation, ReachAggregation::merge);
                }
            }
        }

        Map<String, YouTubeReachReportResult> result = new LinkedHashMap<>();
        for (Map.Entry<String, DateRange> entry : ranges.entrySet()) {
            String videoId = entry.getKey();
            ReachAggregation aggregation = totals.get(videoId);
            if (aggregation == null || aggregation.rowCount == 0) {
                result.put(videoId, YouTubeReachReportResult.unavailable());
                continue;
            }
            Double ctr = aggregation.ctrImpressionWeight == 0 ? null
                    : aggregation.weightedCtr / aggregation.ctrImpressionWeight;
            result.put(videoId, new YouTubeReachReportResult(aggregation.impressions, ctr, true));
        }
        return result;
    }

    private Map<String, YouTubeReachReportResult> unavailableFor(Set<String> videoIds) {
        Map<String, YouTubeReachReportResult> result = new LinkedHashMap<>();
        videoIds.forEach(id -> result.put(id, YouTubeReachReportResult.unavailable()));
        return result;
    }

    private String findOrCreateJob() {
        JsonNode jobs = getJson(BASE_URL + "/jobs");
        if (jobs != null && jobs.has("jobs")) {
            for (JsonNode job : jobs.get("jobs")) {
                if (REPORT_TYPE_ID.equals(job.path("reportTypeId").asText())) {
                    return job.path("id").asText(null);
                }
            }
        }

        try {
            JsonNode created = youTubeWebClient.post()
                    .uri(BASE_URL + "/jobs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("reportTypeId", REPORT_TYPE_ID,
                            "name", "YouTube reach analysis"))
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block();
            return created == null ? null : created.path("id").asText(null);
        } catch (RuntimeException ex) {
            // Job creation is idempotent at the application level; a concurrent existing job is
            // discovered on the next request. Do not turn report bootstrapping into a 500 response.
            return null;
        }
    }

    /**
     * Every report covering {@code from} onwards, following all pages. YouTube sometimes issues a day's
     * report again (corrected data); only the newest copy of each day is kept, so days are not counted twice.
     * Returns null when the list could not be read.
     */
    private List<JsonNode> listReports(String jobId, LocalDate from) {
        Map<String, JsonNode> newestPerDay = new LinkedHashMap<>();
        String pageToken = null;
        for (int page = 0; page < MAX_REPORT_PAGES; page++) {
            String uri = BASE_URL + "/jobs/" + jobId + "/reports?startTimeAtOrAfter=" + from.minusDays(1) + "T00:00:00Z"
                    + (pageToken == null ? "" : "&pageToken=" + java.net.URLEncoder.encode(pageToken, java.nio.charset.StandardCharsets.UTF_8));
            JsonNode body = getJson(uri);
            if (body == null) return page == 0 ? null : new ArrayList<>(newestPerDay.values());
            for (JsonNode report : body.path("reports")) {
                String day = report.path("startTime").asText("") + "|" + report.path("endTime").asText("");
                JsonNode existing = newestPerDay.get(day);
                if (existing == null || report.path("createTime").asText("").compareTo(existing.path("createTime").asText("")) > 0) {
                    newestPerDay.put(day, report);
                }
            }
            pageToken = body.path("nextPageToken").asText(null);
            if (pageToken == null || pageToken.isBlank()) break;
        }
        return new ArrayList<>(newestPerDay.values());
    }

    /**
     * Why impressions and click-through rate are (not) available: the reporting job, when it was
     * created, and the newest day the reports cover. Used to explain a missing reach section.
     */
    public Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        Fetched jobs = fetch(BASE_URL + "/jobs");
        if (jobs.error() != null) {
            s.put("state", "ERROR");
            boolean disabled = jobs.error().contains("SERVICE_DISABLED") || jobs.error().contains("accessNotConfigured")
                    || jobs.error().contains("has not been used") || jobs.error().contains("is disabled");
            boolean scope = jobs.error().contains("SCOPE") || jobs.error().contains("insufficient");
            s.put("message", "YouTube refused the Reporting API request: " + jobs.error() + ". "
                    + (disabled ? "Enable the \"YouTube Reporting API\" in Google Cloud Console for the project that owns this app's OAuth client, wait a few minutes, then try again."
                    : scope ? "Disconnect and connect Google again so the app is granted the yt-analytics.readonly permission."
                    : "Check that the \"YouTube Reporting API\" is enabled in Google Cloud Console for this app's project."));
            return s;
        }
        JsonNode job = null;
        for (JsonNode j : jobs.body().path("jobs")) {
            if (REPORT_TYPE_ID.equals(j.path("reportTypeId").asText())) { job = j; break; }
        }
        if (job == null) {
            s.put("state", "NO_JOB");
            s.put("message", "No reach reporting job exists yet. Opening a check-up creates one; YouTube's first reports arrive within about 2 days.");
            return s;
        }
        s.put("jobId", job.path("id").asText(null));
        s.put("jobCreated", job.path("createTime").asText(null));
        Fetched reports = fetch(BASE_URL + "/jobs/" + job.path("id").asText() + "/reports?startTimeAtOrAfter="
                + LocalDate.now(java.time.ZoneOffset.UTC).minusDays(60) + "T00:00:00Z");
        if (reports.error() != null) {
            s.put("state", "ERROR");
            s.put("message", "Listing reach reports failed (" + reports.error() + ").");
            return s;
        }
        LocalDate newest = null;
        LocalDate oldest = null;
        JsonNode newestReport = null;
        int count = 0;
        for (JsonNode r : reports.body().path("reports")) {
            LocalDate day = parseDate(r.path("startTime").asText(null));
            if (day == null) continue;
            count++;
            if (newest == null || day.isAfter(newest)) { newest = day; newestReport = r; }
            if (oldest == null || day.isBefore(oldest)) oldest = day;
        }
        if (newestReport != null) s.put("newestReportSample", sample(newestReport.path("downloadUrl").asText(null)));
        s.put("reportsInLast60Days", count);
        s.put("oldestReportDay", oldest == null ? null : oldest.toString());
        s.put("newestReportDay", newest == null ? null : newest.toString());
        s.put("morePages", reports.body().hasNonNull("nextPageToken"));
        if (count == 0) {
            s.put("state", "WAITING_FOR_FIRST_REPORTS");
            s.put("message", "The reach reporting job exists (created " + s.get("jobCreated") + ") but YouTube has not delivered any reports yet. The first ones usually arrive within 2 days of the job being created.");
        } else {
            s.put("state", "READY");
            s.put("message", "Reach reports cover " + oldest + " to " + newest + ".");
        }
        return s;
    }

    /** Column names, one row's date and click-through value, and whether dates parse: no video IDs or titles. */
    private Map<String, Object> sample(String downloadUrl) {
        Map<String, Object> out = new LinkedHashMap<>();
        String csv = downloadUrl == null ? null : downloadReport(downloadUrl);
        if (csv == null || csv.isBlank()) {
            out.put("downloaded", false);
            return out;
        }
        String[] lines = csv.split("\\R");
        List<String> headers = parseCsvLine(lines[0]);
        out.put("downloaded", true);
        out.put("columns", headers);
        out.put("rows", lines.length - 1);
        int dateIndex = headers.indexOf(DATE_COLUMN), ctrIndex = headers.indexOf(CTR_COLUMN);
        double maxCtr = 0;
        for (int i = 1; i < lines.length; i++) {
            List<String> values = parseCsvLine(lines[i]);
            if (i == 1 && dateIndex >= 0 && values.size() > dateIndex) {
                out.put("sampleDate", values.get(dateIndex));
                out.put("sampleDateParses", parseDate(values.get(dateIndex)) != null);
            }
            if (ctrIndex >= 0 && values.size() > ctrIndex) {
                Double ctr = parseDouble(values.get(ctrIndex));
                if (ctr != null) maxCtr = Math.max(maxCtr, ctr);
            }
        }
        out.put("highestClickThroughValue", maxCtr);
        return out;
    }

    private record Fetched(JsonNode body, String error) {}

    private Fetched fetch(String uri) {
        try {
            JsonNode body = youTubeWebClient.get().uri(java.net.URI.create(uri)).retrieve().bodyToMono(JsonNode.class).block();
            return new Fetched(body == null ? objectMapper.createObjectNode() : body, null);
        } catch (org.springframework.web.reactive.function.client.WebClientResponseException ex) {
            log.warn("REPORTING_API_ERROR | uri={} | status={} | body={}", uri.replaceAll("\\?.*", ""), ex.getStatusCode().value(),
                    ex.getResponseBodyAsString().replaceAll("\\s+", " ").substring(0, Math.min(300, ex.getResponseBodyAsString().length())));
            return new Fetched(null, "HTTP " + ex.getStatusCode().value() + googleReason(ex.getResponseBodyAsString()));
        } catch (RuntimeException ex) {
            log.warn("REPORTING_API_ERROR | uri={} | error={}", uri.replaceAll("\\?.*", ""), ex.getMessage());
            return new Fetched(null, ex.getClass().getSimpleName());
        }
    }

    /** Google's own explanation from an error body, e.g. " (SERVICE_DISABLED: YouTube Reporting API has not been used in project …)". */
    private String googleReason(String body) {
        try {
            JsonNode error = objectMapper.readTree(body).path("error");
            String reason = error.path("details").path(0).path("reason").asText(error.path("errors").path(0).path("reason").asText(""));
            String message = error.path("message").asText("");
            if (message.length() > 220) message = message.substring(0, 220) + "…";
            String text = (reason.isBlank() ? "" : reason + ": ") + message;
            return text.isBlank() ? "" : " (" + text + ")";
        } catch (Exception e) {
            return "";
        }
    }

    private JsonNode getJson(String uri) {
        return fetch(uri).body();
    }

    private String downloadReport(String downloadUrl) {
        try {
            return youTubeWebClient.get()
                    .uri(downloadUrl)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private ReachAggregation parseCsv(String csv, String videoId, LocalDate startDate, LocalDate endDate) {
        List<String> headers;
        try (BufferedReader reader = new BufferedReader(new StringReader(csv))) {
            String headerLine = reader.readLine();
            if (headerLine == null) return ReachAggregation.empty();
            headers = parseCsvLine(headerLine);

            Map<String, Integer> indexes = new HashMap<>();
            for (int i = 0; i < headers.size(); i++) {
                indexes.put(headers.get(i), i);
            }
            Integer dateIndex = indexes.get(DATE_COLUMN);
            Integer videoIndex = indexes.get(VIDEO_ID_COLUMN);
            Integer impressionsIndex = indexes.get(IMPRESSIONS_COLUMN);
            Integer ctrIndex = indexes.get(CTR_COLUMN);
            if (dateIndex == null || videoIndex == null || impressionsIndex == null || ctrIndex == null) {
                return ReachAggregation.empty();
            }

            long impressions = 0L;
            double weightedCtr = 0.0;
            long ctrImpressionWeight = 0L;
            int rowCount = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                List<String> values = parseCsvLine(line);
                int requiredIndex = Math.max(Math.max(dateIndex, videoIndex), Math.max(impressionsIndex, ctrIndex));
                if (values.size() <= requiredIndex || !videoId.equals(values.get(videoIndex))) continue;

                LocalDate date = parseDate(values.get(dateIndex));
                if (date == null || date.isBefore(startDate) || date.isAfter(endDate)) continue;

                long rowImpressions = parseLong(values.get(impressionsIndex));
                if (rowImpressions < 0) continue;
                rowCount++;
                impressions += rowImpressions;

                Double rowCtr = parseDouble(values.get(ctrIndex));
                if (rowCtr != null && rowImpressions > 0) {
                    weightedCtr += rowCtr * rowImpressions;
                    ctrImpressionWeight += rowImpressions;
                }
            }
            return new ReachAggregation(impressions, weightedCtr, ctrImpressionWeight, rowCount);
        } catch (Exception ex) {
            return ReachAggregation.empty();
        }
    }

    public record DateRange(LocalDate startDate, LocalDate endDate) {
        public DateRange {
            if (startDate == null || endDate == null || startDate.isAfter(endDate)) {
                throw new IllegalArgumentException("A reach date range must have a start date on or before its end date");
            }
        }
    }

    private List<String> parseCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (ch == ',' && !quoted) {
                values.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        values.add(current.toString().trim());
        return values;
    }

    /** Report CSVs write dates as YYYYMMDD (20261205); report metadata uses ISO timestamps. Both are accepted. */
    static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (v.matches("\\d{8}")) {
            try {
                return LocalDate.parse(v, java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
            } catch (RuntimeException ex) {
                return null;
            }
        }
        try {
            return LocalDate.parse(value.substring(0, Math.min(value.length(), 10)));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private long parseLong(String value) {
        try { return Long.parseLong(value); }
        catch (RuntimeException ex) { return 0L; }
    }

    private Double parseDouble(String value) {
        try { return Double.valueOf(value); }
        catch (RuntimeException ex) { return null; }
    }

    private record ReachAggregation(long impressions, double weightedCtr, long ctrImpressionWeight, int rowCount) {
        private static ReachAggregation empty() {
            return new ReachAggregation(0L, 0.0, 0L, 0);
        }

        private ReachAggregation merge(ReachAggregation other) {
            return new ReachAggregation(impressions + other.impressions,
                    weightedCtr + other.weightedCtr,
                    ctrImpressionWeight + other.ctrImpressionWeight,
                    rowCount + other.rowCount);
        }
    }
}
