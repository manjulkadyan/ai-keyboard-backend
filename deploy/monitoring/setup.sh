#!/usr/bin/env bash
# Creates kb-api's log-based metrics, an e-mail notification channel, the uptime check and the alert policies.
# Safe to re-run: metrics are updated in place; the uptime check, channel and policies are created only if no
# resource with the same display name exists. See README.md in this folder.
#
#   PROJECT_ID=my-proj DOMAIN=api.example.com ALERT_EMAIL=ops@example.com deploy/monitoring/setup.sh
set -euo pipefail

: "${PROJECT_ID:?set PROJECT_ID}"
: "${DOMAIN:?set DOMAIN (the kb-api host behind the load balancer, no scheme)}"
: "${ALERT_EMAIL:?set ALERT_EMAIL}"

here="$(cd "$(dirname "$0")" && pwd)"
gc() { gcloud --project "$PROJECT_ID" "$@"; }

echo "== log-based metrics"
for file in "$here"/metrics/*.yaml; do
  name="$(basename "$file" .yaml)"
  if gc logging metrics describe "$name" >/dev/null 2>&1; then
    gc logging metrics update "$name" --config-from-file="$file" >/dev/null
    echo "updated $name"
  else
    gc logging metrics create "$name" --config-from-file="$file" >/dev/null
    echo "created $name"
  fi
done

echo "== notification channel"
channel="$(gc beta monitoring channels list --filter="displayName=\"kb-api alerts\"" --format='value(name)' | head -n1)"
if [[ -z "$channel" ]]; then
  channel="$(gc beta monitoring channels create --display-name="kb-api alerts" --type=email \
    --channel-labels=email_address="$ALERT_EMAIL" --format='value(name)')"
  echo "created $channel (confirm the e-mail if Google asks)"
else
  echo "exists $channel"
fi

echo "== uptime check"
if ! gc monitoring uptime list-configs --filter="displayName=\"kb-api healthz\"" --format='value(name)' | grep -q .; then
  gc monitoring uptime create "kb-api healthz" --resource-type=uptime-url \
    --resource-labels=host="$DOMAIN",project_id="$PROJECT_ID" --protocol=https --path=/healthz --period=5 \
    >/dev/null
  echo "created kb-api healthz"
else
  echo "exists kb-api healthz"
fi

echo "== alert policies"
# A new log-based metric can take a few minutes before a policy on it is accepted. Re-run if one fails.
existing="$(gc beta monitoring policies list --format='value(displayName)')"
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
for file in "$here"/policies/*.json; do
  display="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["displayName"])' "$file")"
  if grep -Fxq "$display" <<<"$existing"; then
    echo "exists $display"
    continue
  fi
  sed -e "s|__CHANNEL__|$channel|g" -e "s|__DOMAIN__|$DOMAIN|g" "$file" >"$tmp"
  gc beta monitoring policies create --policy-from-file="$tmp" >/dev/null
  echo "created $display"
done

echo "Done. Also set a billing budget alert (README.md, step 4) and an Anthropic workspace spend limit."
