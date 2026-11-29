# kb-api monitoring and alerting

kb-api writes one JSON object per log line to stdout (`CloudLoggingLayout`). Cloud Run turns each line into a
log entry with `severity`, `jsonPayload` and, when the load balancer sent a trace header, the request's trace.
This folder turns those lines into metrics and alerts.

Nothing here carries request text. Access lines hold only the `LogField` allow-list (uid hash, route, status,
latency, error code, model, token counts, stream outcome, first-text time, request id and trace).

## 1. Set it up

Run once per project, after the first deploy has written some logs:

```sh
PROJECT_ID=my-proj DOMAIN=api.example.com ALERT_EMAIL=ops@example.com deploy/monitoring/setup.sh
```

It creates:

| Kind | Name | What it shows |
|---|---|---|
| Log metric | `kbapi_requests` | Requests by `route`, `status` and `error_code` (`quota`, `rate_limited`, `ai_paused`, `app_check`, `auth`, `upstream_*`, ...) |
| Log metric | `kbapi_latency` | Whole-call latency by route (for streamed AI calls, until the stream ended) |
| Log metric | `kbapi_first_text` | Time to the first AI text by route and model |
| Log metric | `kbapi_stream_outcome` | How streamed AI replies ended after 200: `completed`, `refused`, `upstream_error`, `unusable`, `aborted` |
| Log metric | `kbapi_output_tokens` | Output tokens per AI call by model |
| Log metric | `kbapi_ops_events` | WARNING and ERROR lines and audit lines by logger and event (`spend_breaker_open`, `account_delete`, ...) |
| Uptime check | `kb-api healthz` | `https://DOMAIN/healthz` every 5 minutes from several regions |
| Alert | 5xx errors | More than 10 in 5 minutes |
| Alert | App Check or auth refusals spike | More than 100 in 10 minutes |
| Alert | AI spend breaker opened | Any |
| Alert | AI provider errors | More than 20 failed streams in 10 minutes |
| Alert | Play RTDN not accepted | Any non-204 in 15 minutes |
| Alert | Account deletion failed | Any 5xx on `/v1/account/delete` in 15 minutes |
| Alert | Play billing errors | More than 3 billing ERROR lines in 15 minutes |
| Alert | AI first text is slow | p95 above 4 s for 15 minutes |
| Alert | /healthz is down | Uptime check failing for 5 minutes |

Tune the thresholds in `policies/*.json` after the first weeks of real traffic. The script skips policies that
already exist by display name, so delete a policy in the console before re-running with a new threshold.

## 2. Check that it works

1. After a deploy, open Logs Explorer with `resource.labels.service_name="kb-api"`. Lines must show a severity
   (INFO, WARNING, ERROR), not DEFAULT, and access lines must show fields such as `jsonPayload.route`.
2. Call `curl -i https://DOMAIN/v1/quota` with no headers. A line with `status: 401` and `error_code: "app_check"`
   appears.
3. In Monitoring → Metrics Explorer, pick `logging/user/kbapi_requests`. The 401 shows within a few minutes.
4. Monitoring → Alerting lists the policies, and Uptime checks lists `kb-api healthz` as passing.

## 3. Investigate a problem

Useful Logs Explorer queries (add `resource.labels.service_name="kb-api"`):

| Question | Query |
|---|---|
| All server errors | `jsonPayload.logger="kbapi.access" AND jsonPayload.status>=500` |
| One request the app reported | `jsonPayload.request_id="<id>"` |
| One user's calls (from a uid hash) | `jsonPayload.uid_hash="<hash>"` |
| Streams that failed after 200 | `jsonPayload.stream_outcome=("upstream_error" OR "unusable")` |
| Quota and rate-limit refusals | `jsonPayload.error_code=("quota" OR "rate_limited")` |
| Spend breaker history | `jsonPayload.event=("spend_breaker_open" OR "spend_breaker_closed")` |
| Deletions | `jsonPayload.logger="kbapi.audit" AND jsonPayload.event="account_delete"` |
| Billing problems | `jsonPayload.logger=~"^kbapi.billing" AND severity>=WARNING` |

**From the app to the server.** Every kb-api response carries an `X-Request-Id` header. The app stores the last
one as the Crashlytics custom key `kbapi_last_request_id`, together with `kbapi_last_route` and
`kbapi_last_status`, and adds a breadcrumb for each failed call. Take the id from the Crashlytics event and search
`jsonPayload.request_id="<id>"`. Requests that came through the load balancer also have a trace, so "View trace
details" shows every line of that request.

## 4. Spend and quota guards outside kb-api

- **GCP budget:** `gcloud billing budgets create --billing-account=ACCOUNT_ID --display-name="kb-api monthly"
  --budget-amount=100USD --threshold-rule=percent=0.5 --threshold-rule=percent=0.9 --threshold-rule=percent=1.0`
- **Anthropic:** use a production-only workspace and key, set a monthly spend limit on it and turn on usage
  e-mails. kb-api's own breaker (`HOURLY_SPEND_LIMIT_USD`) is per hour and is not a monthly cap.
