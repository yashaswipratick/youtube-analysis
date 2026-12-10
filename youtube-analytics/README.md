# YouTube Analytics API

Spring Boot REST API for Google OAuth and YouTube Studio Analytics, focused on growing one creator channel: individual video improvement, channel growth, Shorts, on-camera speaking, content creation (VlogScript Studio) and new video ideas.

## Run

Requires Java 17 and Maven. Set `youtube.oauth.credentials-file` (or `YOUTUBE_OAUTH_CREDENTIALS_FILE`) to a local JSON file containing the Google OAuth `client-id` and `client-secret`, then run:

```sh
mvn spring-boot:run
```

Application APIs are rooted at `/api/youtube-analytics/v1`. Analytics endpoints are under `/analytics`, local YouTube Data API compatibility endpoints under `/youtube`, and OAuth helper endpoints under `/oauth`. OpenAPI documentation is available at `/swagger-ui/index.html` while the application is running.

### Cassandra persistence

The application uses local Cassandra as the **only database** for creator-owned records and OAuth authorized clients. OAuth access and refresh token values are stored in the `oauth2_authorized_client` table, without an HTTP-session authorized-client cache. No separate token-encryption key or client-secret-derived token key is configured, so protect access to the local Cassandra service and its disk files.

- `creator_coach_record_by_id` — profiles, transcripts, reports, plans, checklist/action state and other creator records.
- `creator_coach_record_ids_by_owner` — owner-scoped index used to remove a creator's records.
- `oauth2_authorized_client` — the sole durable token store.

**Cassandra requires keyspace names to use alphanumeric characters or underscores.** The application/repository name remains `youtube-analytics`, but the actual Cassandra keyspace is `youtube_analytics`; Cassandra rejects a hyphenated keyspace name even when quoted.

Local defaults use `127.0.0.1:9042` and datacenter `datacenter1`. Override them with `CASSANDRA_CONTACT_POINT`, `CASSANDRA_PORT`, and `CASSANDRA_LOCAL_DATACENTER`. The DDL is checked into `src/main/resources/cassandra-schema.cql`.

The application clears the Cassandra OAuth token table before accepting requests on startup and again during graceful shutdown. A new Google authorization is therefore required for each application run. Both OAuth login and the API token manager use the Cassandra-only authorized-client repository. Tokens still exist transiently in request-processing memory while Spring Security makes an authenticated Google API request; no separate in-memory token cache is maintained.


### YouTube Studio analytics reports

Analytics report endpoints are under `/api/youtube-analytics/v1/analytics`:

| Endpoint | Purpose |
| --- | --- |
| `GET /reports/overview` | Views, watch time, subscriber gains/losses/net change, average view duration/percentage, likes, comments and shares |
| `GET /reports/videos/top` | Top videos by views with watch time, retention averages, subscribers gained and shares |
| `GET /reports/videos/compare?videoIds=ID1&videoIds=ID2` | Compare up to 50 selected videos side by side |
| `GET /reports/audience` | Unique viewers, watch time/views for subscribed vs. unsubscribed viewers, age and gender breakdown |
| `GET /reports/formats` | Shorts, video-on-demand and livestream breakdown where available |
| `GET /reports/traffic-sources` | Browse, Suggested, YouTube Search, External, Shorts feed and other traffic source categories |
| `GET /reports/search-terms` | Search terms that generated views for channel videos |
| `GET /reports/videos/benchmarks?limit=15` | First 48-hour (date-granular approximation) and first 28-day metrics for the latest 1–15 uploads, including views, average view duration/percentage, subscribers gained, shares, traffic source, impressions and CTR when Reporting API CSVs are ready |
| `GET /video/{videoId}/reach` | Impressions and impressions click-through rate for one video |

All date-scoped analytics endpoints use `lastNDays` only (1–3650), for example `GET /api/youtube-analytics/v1/analytics/video/sMMJS_Hp8KI?lastNDays=7`. If omitted, the API defaults to the last 28 YouTube reporting days. The public API no longer accepts `startDate` or `endDate` request parameters. For video-specific reports, the API internally uses local video-details metadata (`data.publish_date`) and clamps the analytics start date to the video's publication reporting day. Reporting days use America/Los_Angeles. The bulk `POST /videos` and `POST /recommendations` request bodies also use `lastNDays`.

**Video metric freshness:** the single-video endpoint also fetches current public counters from YouTube Data API v3. When `lastNDays` covers the video's entire lifetime, `metrics.views`, `metrics.likes`, and `metrics.comments` use those current counts; the original processed Analytics API values are retained in `analyticsMetrics`. Current counters are also returned in `currentStatistics`, and `dataFreshness` explains the source. For a shorter date-filtered window, lifetime counters are not substituted. `engagedViews`, watch time, retention and subscriber metrics still come from YouTube Analytics API v2 and may lag by 48–72 hours; the public Data API does not expose a live engaged-views counter.

The OAuth scopes include `yt-analytics.readonly`; revenue and monetary reports are intentionally not part of this project. The YouTube Analytics API's data is not real-time and commonly lags by 48–72 hours; the Reporting API generates daily CSV files asynchronously. The 48-hour benchmark is therefore not an exact rolling 48-hour measurement. See `docs/youtube-studio-analytics-coverage.md` for the coverage matrix and limitations.

OpenAI analysis is optional and uses `OPENAI_API_KEY_FILE`, `OPENAI_BASE_URL`, and `OPENAI_MODEL`.

## Separate analytics UI and backend

The backend is API-only. It does not package or serve `front-end/`. Run it from the project root:

```sh
mvn spring-boot:run
```

The backend listens on `http://localhost:8080` by default. Its root returns backend-service JSON, the API routes remain under `/api/youtube-analytics/v1`, and the direct Google OAuth URL is `http://localhost:8080/oauth2/authorization/google`. A direct OAuth login finishes on the backend's `/api/youtube-analytics/v1/oauth/success` JSON response.

**Google OAuth redirect URI (local development):** the backend callback is explicitly pinned to `http://localhost:8080/login/oauth2/code/google`. In Google Cloud Console, use the **Web application** OAuth client whose client ID is configured in this app, then open **APIs & Services → Credentials → Authorized redirect URIs** and add this exact URI. Do not use a Desktop application client for this Spring Boot web-server flow. Do not add the frontend origin (`http://localhost:3000`) as the redirect URI; it is only the UI origin. For a deployed backend, set `GOOGLE_REDIRECT_URI` to the exact public callback, for example `https://YOUR_API_HOST/login/oauth2/code/google`, and register that same URI in Google Cloud Console. The scheme, hostname, port, path and trailing slash must match exactly. When changing `SERVER_PORT`, also change `GOOGLE_REDIRECT_URI` and the Google Cloud Console entry.

Run the independent UI in a second terminal:

```sh
python3 -m http.server 3000 --bind 127.0.0.1 --directory front-end
```

Open `http://localhost:3000/` (use `localhost` consistently rather than switching between `localhost` and `127.0.0.1` during sign-in). The UI's backend base URL is configured in `front-end/config.js` (`apiBaseUrl`, default `http://localhost:8080`). The UI sign-in button starts OAuth through the backend's `/api/youtube-analytics/v1/oauth/start` route; that flow returns to the UI after sign-in, while directly opening the OAuth URL above displays the backend success response. The backend root (`/`) returns JSON service metadata, never the UI.

To change the backend port, start it with `SERVER_PORT=8090 mvn spring-boot:run`, set `GOOGLE_REDIRECT_URI=http://localhost:8090/login/oauth2/code/google`, and update `apiBaseUrl` in `front-end/config.js` to `http://localhost:8090`. Also set `CORS_ALLOWED_ORIGINS` if the frontend origin changes, and `UI_BASE_URL` if the UI URL changes. Register the same `GOOGLE_REDIRECT_URI` value in the Google OAuth client's authorized redirect URIs; Google redirects to the Spring Boot callback port, never the UI port. CORS origins are configured with `CORS_ALLOWED_ORIGINS` (comma-separated).

### One workspace: a weekly plan and six sections

`http://localhost:3000/` is the only dashboard page. It opens on **This week**, a plan that pulls the other pages together. The sidebar then has one section per focus area, and each section has tabs (routes such as `#/shorts/library`):

| Section | Tabs | Built from |
| --- | --- | --- |
| **This week** (`#/week`, start page) | This week, Progress | `GET /analytics/workspace/week?targetDate=`: one plan from the 1M tracker, the latest upload's check-up, Shorts coach, the last 7 days of publishing and your best recent video, with actions you can tick off (`POST /analytics/workspace/progress/actions`); `GET /analytics/workspace/progress`: speaking, upload and weekly-plan history with trends |
| **Video Doctor** (`#/video`) | New upload check-up, Deep-dive, Story coach report | `GET /analytics/workspace/video/checkup?videoId=`: an upload against your earlier uploads of the same format at the same age, diagnosed as packaging, retention, reach or conversion; workspace video analysis; Creator Coach report. A video much longer than your usual is judged on minutes watched, not % viewed. When the Reporting API has no impressions, type them in from Studio (`POST /analytics/workspace/video/checkup/reach`); click-through rate without your own history is judged against YouTube's typical 2–10%. `GET /analytics/workspace/reach/status` explains why reach data is missing. Deep-dive also shows the YouTube Studio "Content" table numbers (`GET /analytics/workspace/video/studio-numbers?videoId=&startDate=&endDate=`, since publishing by default), each labelled with its source; unique, new, returning and regular viewers and "stayed to watch" are YouTube Studio only |
| **Growth** (`#/growth`) | 1M tracker, Overview, Channel, Long-form, Period reports, My progress | `GET /analytics/workspace/growth/milestone` (pace, projections, target date, milestones); workspace channel/reports; Creator Coach progress |
| **Shorts Lab** (`#/shorts`) | Shorts coach, Overview, Library, Performance, Shorts vs long-form | `GET /analytics/workspace/shorts/coach`: Shorts ranked by subscribers per 1,000 views, length buckets, loops, early swipes, weekly cadence and traffic sources; Shorts-only views and the format comparison |
| **Speaking Coach** (`#/speaking`) | Analyze a video | `GET`/`POST /analytics/workspace/speaking/{videoId}`: pace, filler words, opening 30 seconds, section-by-section retention drops, repeated phrases, silences |
| **Studio** (`#/studio`) | VlogScript Studio, Script check, Next video planner, My style | VlogScript Studio; `GET /analytics/workspace/script/episodes` and `GET /analytics/workspace/script/check?tripId=&episodeId=`: spoken length at your Speaking Coach pace, the opening (length, greeting first), written filler words, long sentences, plus your speaking focus; Creator Coach planner and style |
| **Ideas** (`#/ideas`) | Idea finder, Keyword lab, Similar videos, Video vs competitor | `GET /analytics/workspace/ideas?topic=&format=`: outlier videos (views ≥ 2× channel subscribers), coverage against your titles, title patterns, search suggestions, follow-ups; **Draft in Studio** (`POST /analytics/workspace/script/draft`) adds an idea as a five-act episode in the "Idea drafts" trip, with an opening note from your best opening so far; keyword, benchmark and competitor tools |

Progress history is stored in Cassandra (`progress_record_by_owner`, keyed by the signed-in Google account): each Speaking Coach run, upload check-up and weekly plan saves a small snapshot, and **Delete my data** removes it with the rest of the creator's records, including VlogScript trips and scripts.

The 1M tracker, Speaking Coach, Idea finder, upload check-up, Shorts coach, weekly plan, progress and script check keep their calculations in pure classes (`GrowthMilestoneCalculator`, `SpeechAnalyzer`, `IdeaScorer`, `UploadCheckupCalculator`, `ShortsCoachCalculator`, `WeeklyPlanBuilder`, `ProgressCalculator`, `ScriptCoachCalculator`, `VideoStudioNumbers`) with unit tests. Speaking Coach reads captions only for your own videos (YouTube's captions API restriction) and measures words and timestamps, not tone or energy; a transcript can be pasted instead. Each Idea finder run uses about 104 of the default 10,000 daily YouTube Data API quota units.

Creator Coach (`creator-coach.html`) and VlogScript Studio (`vlogscript-studio/`) are embedded in their tabs and can still be opened on their own. Clicking any video title opens it in Video Doctor. Shorts are identified by duration (180 seconds or less), an approximation rather than YouTube's Shorts-tab classification, and Shorts and long-form are compared only within their own format.

The workspace layer is under `/api/youtube-analytics/v1/analytics/workspace` and provides channel/video analysis, Shorts/long-form comparison, upload consistency, keyword opportunity candidates, public comparable videos, and rolling period reports. See [docs/youtube-analytics-ui.md](docs/youtube-analytics-ui.md) for endpoint contracts, metric limitations, and definitions.

Keyword opportunity scores are heuristic estimates, not measured CTR or search volume. CTR is reported only as a measured video-level reach metric when YouTube Reporting API data is available. Competitor retention, watch time, audience metrics, revenue, and CTR are not exposed by public endpoints and are not invented.

### OAuth and Google API setup

- Enable **YouTube Data API v3** for the Google Cloud project associated with the OAuth client.
- Google sign-in is initiated at `/oauth2/authorization/google` (Spring Security's OAuth protocol endpoint); the current user's OAuth token is used for YouTube requests. The app's OAuth status/success helper APIs are under `/api/youtube-analytics/v1/oauth`.
- The configuration includes `youtube.readonly` plus `youtube.force-ssl`. Google uses the latter for OAuth-protected caption listing/download; sign out and authorize again if the newly added scope has not been consented to.
- All YouTube data comes directly from Google's official APIs using the signed-in user's OAuth token; no third-party API is used. Public read operations consume Google's project quota.
- Google does not provide an official public endpoint for channel Community posts, arbitrary public transcripts, or a direct related-video/Shorts-tab feed. For transcript access, this implementation uses Google's captions API and can only fetch tracks the signed-in account is authorized to edit. Related videos and Shorts are best-effort approximations, clearly annotated in their responses.

Swagger: `/swagger-ui/index.html`  
OpenAPI JSON: `/v3/api-docs`
