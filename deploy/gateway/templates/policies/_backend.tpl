{{- define "pay.backend" -}}
apiVersion: gateway.envoyproxy.io/v1alpha1
kind: BackendTrafficPolicy
metadata:
  name: {{ .name }}
  namespace: loadup-pay
spec:
  targetRefs:
    - group: gateway.networking.k8s.io
      kind: HTTPRoute
      name: {{ .name }}
  requestBuffer:
    limit: {{ .policy.bodyLimit }}
  rateLimit:
    local:
      rules:
        - limit:
            requests: {{ .policy.localRps }}
            unit: Second
{{- end }}
