{{- define "pay.localSni" -}}
static_resources:
  listeners:
    - name: tls
      address: { socket_address: { address: 0.0.0.0, port_value: 8443 } }
      listener_filters:
        - name: envoy.filters.listener.tls_inspector
          typed_config:
            "@type": type.googleapis.com/envoy.extensions.filters.listener.tls_inspector.v3.TlsInspector
      filter_chains:
        {{- range $key, $entry := .Values.gateways }}
        - filter_chain_match: { server_names: [{{ $entry.hostname | quote }}] }
          filters:
            - name: envoy.filters.network.tcp_proxy
              typed_config:
                "@type": type.googleapis.com/envoy.extensions.filters.network.tcp_proxy.v3.TcpProxy
                stat_prefix: {{ $key }}
                cluster: {{ $key }}
        {{- end }}
    - name: redirect
      address: { socket_address: { address: 0.0.0.0, port_value: 8080 } }
      filter_chains:
        - filters:
            - name: envoy.filters.network.tcp_proxy
              typed_config:
                "@type": type.googleapis.com/envoy.extensions.filters.network.tcp_proxy.v3.TcpProxy
                stat_prefix: redirect
                cluster: redirect
  clusters:
    {{- range $key := list "admin" "api" "callback" "cashier" "redirect" }}
    - name: {{ $key }}
      connect_timeout: 3s
      type: STRICT_DNS
      dns_lookup_family: V4_ONLY
      load_assignment:
        cluster_name: {{ $key }}
        endpoints:
          - lb_endpoints:
              - endpoint:
                  address:
                    socket_address:
                      address: loadup-pay-{{ ternary "cashier" $key (eq $key "redirect") }}-local.envoy-gateway-system.svc.cluster.local
                      port_value: {{ ternary 80 443 (eq $key "redirect") }}
      {{- if eq $key "admin" }}
      transport_socket:
        name: envoy.transport_sockets.upstream_proxy_protocol
        typed_config:
          "@type": type.googleapis.com/envoy.extensions.transport_sockets.proxy_protocol.v3.ProxyProtocolUpstreamTransport
          config: { version: V2 }
          transport_socket:
            name: envoy.transport_sockets.raw_buffer
            typed_config:
              "@type": type.googleapis.com/envoy.extensions.transport_sockets.raw_buffer.v3.RawBuffer
      {{- end }}
    {{- end }}
{{- end }}
