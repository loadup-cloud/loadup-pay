#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
if [ -z "$(kubectl --context orbstack -n observability get secret grafana-local-tls --ignore-not-found -o name)" ] || [ "${1:-}" = --renew ]; then
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 365 \
    -subj '/CN=grafana.k8s.orb.local' -addext 'subjectAltName=DNS:grafana.k8s.orb.local' \
    -keyout "$d/key" -out "$d/crt"
  kubectl --context orbstack -n observability create secret tls grafana-local-tls \
    --cert="$d/crt" --key="$d/key" --dry-run=client -o yaml > "$d/secret"
  kubectl --context orbstack apply --server-side -f "$d/secret"
fi
kubectl --context orbstack apply -f grafana-orbstack.yaml
