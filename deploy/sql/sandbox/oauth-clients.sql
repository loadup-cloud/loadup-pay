\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path TO loadup_oauth2;

-- client_seeds is a JSON array supplied by the local seed runner. Use encoded
-- BCrypt hashes; keep raw secrets in the deployment's existing secret files.
INSERT INTO oauth2_registered_client (
    id, client_id, client_secret, client_name, client_authentication_methods,
    authorization_grant_types, scopes, client_settings, token_settings
)
SELECT
    'seed.' || seed.client_id,
    seed.client_id,
    seed.secret_hash,
    seed.client_id,
    'client_secret_basic',
    'client_credentials',
    seed.scopes,
    (jsonb_build_object(
        '@class', 'java.util.Collections$UnmodifiableMap',
        'settings.client.require-proof-key', TRUE,
        'settings.client.require-authorization-consent', FALSE,
        'loadup.oauth.enabled', TRUE,
        'loadup.oauth.audience', seed.audience,
        'pay.service.identity', seed.identity,
        'pay.service.principal-type', seed.principal_type
    ) || CASE WHEN seed.merchant_id IS NULL THEN '{}'::jsonb
        ELSE jsonb_build_object('pay.service.merchant-id', seed.merchant_id) END)::text,
    '{
        "@class": "java.util.Collections$UnmodifiableMap",
        "settings.token.reuse-refresh-tokens": true,
        "settings.token.x509-certificate-bound-access-tokens": false,
        "settings.token.id-token-signature-algorithm": ["org.springframework.security.oauth2.jose.jws.SignatureAlgorithm", "RS256"],
        "settings.token.access-token-time-to-live": ["java.time.Duration", "PT5M"],
        "settings.token.access-token-format": {"@class": "org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat", "value": "self-contained"},
        "settings.token.refresh-token-time-to-live": ["java.time.Duration", "PT1H"],
        "settings.token.authorization-code-time-to-live": ["java.time.Duration", "PT5M"],
        "settings.token.device-code-time-to-live": ["java.time.Duration", "PT5M"]
    }'
FROM jsonb_to_recordset(:'client_seeds'::jsonb) AS seed(
    client_id text, secret_hash text, scopes text, audience text,
    identity text, principal_type text, merchant_id text
)
WHERE NOT EXISTS (
    SELECT 1 FROM oauth2_registered_client existing WHERE existing.client_id = seed.client_id
)
ON CONFLICT (id) DO NOTHING;

-- Upgrade only the original sandbox merchant grant. Keep credentials, service
-- registrations and manually edited scopes untouched.
UPDATE oauth2_registered_client AS client
SET scopes = seed.scopes
FROM jsonb_to_recordset(:'client_seeds'::jsonb) AS seed(
    client_id text, merchant_id text, scopes text
)
WHERE client.id = 'seed.alipay-sandbox'
  AND client.client_id = 'alipay-sandbox'
  AND seed.client_id = client.client_id
  AND seed.merchant_id = '20261209010000000000000000000001'
  AND client.client_settings::jsonb ->> 'pay.service.merchant-id' = seed.merchant_id
  AND client.client_settings::jsonb ->> 'pay.service.principal-type' = 'MERCHANT_APP'
  AND client.client_settings::jsonb ->> 'loadup.oauth.audience' = 'acquire'
  AND client.scopes = 'pay:acquire:checkout,pay:product:admit,pay:acquire:refund:create';

COMMIT;
