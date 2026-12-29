/*
 * Copyright (C) 2025-2026 LoadUp Cloud
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.loadup.payment.channel.unionpay;

import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_BINDING_MISMATCH;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_CREDENTIAL_UNAVAILABLE;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.CHANNEL_SIGNATURE_INVALID;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.DEPENDENCY_UNAVAILABLE;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_ARGUMENT;
import static io.github.loadup.payment.execution.error.ChannelResultCodeEnum.INVALID_STATE;
import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.util.DigestUtils;
import io.github.loadup.components.http.HttpCall;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.kms.KmsKeyRef;
import io.github.loadup.components.kms.KmsSignatureAlgorithm;
import io.github.loadup.components.kms.KmsTemplate;
import io.github.loadup.payment.channel.unionpay.UnionpayProperties.Account;
import io.github.loadup.payment.execution.model.ChannelExecutionContext;
import io.github.loadup.payment.execution.model.UnionpayAccountIdentity;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.file.Files;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** ACP 5.1 RSA. The wire certificate is never a trust anchor. */
final class AcpClient {
    private final UnionpayProperties properties;
    private final KmsTemplate kms;
    private final HttpTemplate http;
    private final Clock clock;

    AcpClient(UnionpayProperties properties, KmsTemplate kms, HttpTemplate http, Clock clock) {
        this.properties = properties;
        this.kms = kms;
        this.http = http;
        this.clock = clock;
    }

    String gateway() {
        return properties.baseUrl() + "/gateway/api/frontTransReq.do";
    }

    Account account(ChannelExecutionContext context) {
        var binding = context.binding();
        var account = properties.accounts().get(binding.id());
        if (account == null
                || !(binding.identity() instanceof UnionpayAccountIdentity identity)
                || !account.merId().equals(identity.merId())
                || !account.reference().equals(binding.credentialReference())
                || !account.version().equals(binding.credentialVersion())) {
            throw new CommonException(CHANNEL_BINDING_MISMATCH);
        }
        return account;
    }

    static String canonical(Map<String, String> fields) {
        return new TreeMap<>(fields)
                .entrySet().stream()
                        .filter(e -> !"signature".equals(e.getKey()))
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("&"));
    }

    private static byte[] digest(Map<String, String> fields) {
        return DigestUtils.sha256(canonical(fields)).getBytes(UTF_8);
    }

    private static void outsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new CommonException(INVALID_STATE);
    }

    Map<String, String> sign(Account account, Map<String, String> fields) {
        outsideTransaction();
        var request = new TreeMap<>(fields);
        request.put("version", "5.1.0");
        request.put("encoding", "UTF-8");
        request.put("signMethod", "01");
        request.put("certId", account.certId());
        request.put("merId", account.merId());
        request.put("accessType", "0");
        var key = new KmsKeyRef(account.signingKeyName(), account.signingKeyVersion());
        var signed = kms.sign(key, KmsSignatureAlgorithm.RSA_SHA256_PKCS1, digest(request));
        if (signed == null
                || signed.algorithm() != KmsSignatureAlgorithm.RSA_SHA256_PKCS1
                || !key.name().equals(signed.keyName())
                || key.version() != signed.version()) {
            throw new CommonException(CHANNEL_CREDENTIAL_UNAVAILABLE);
        }
        request.put("signature", signed.base64());
        return Map.copyOf(request);
    }

    Map<String, String> exchange(Account account, Map<String, String> fields) {
        String body = sign(account, fields).entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), UTF_8))
                .collect(Collectors.joining("&"));
        var response = http.exchange(
                "unionpay",
                "00".equals(fields.get("txnType")) ? "query" : "back",
                new HttpCall(
                        Map.of(),
                        Map.of(),
                        Map.of("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8"),
                        body));
        if (response == null || !response.getStatusCode().is2xxSuccessful()) {
            throw new CommonException(DEPENDENCY_UNAVAILABLE);
        }
        var data = verify(account, response.getBody());
        // A query echoes the original transaction type, not the query type.
        match(data, "orderId", fields.get("orderId"));
        match(data, "txnTime", fields.get("txnTime"));
        if ("00".equals(fields.get("txnType"))) return data;
        for (String key : List.of("txnType", "txnSubType", "bizType")) {
            match(data, key, fields.get(key));
        }
        return data;
    }

    static void match(Map<String, String> data, String key, String expected) {
        if (expected == null || !expected.equals(data.get(key))) throw new CommonException(CHANNEL_BINDING_MISMATCH);
    }

    static Map<String, String> parse(byte[] body) {
        if (body == null || body.length == 0 || body.length > 65536) throw new CommonException(INVALID_ARGUMENT);
        var fields = new TreeMap<String, String>();
        try {
            for (String pair : new String(body, UTF_8).split("&", -1)) {
                int pos = pair.indexOf('=');
                if (pos < 1 || pos > 64) throw new CommonException(INVALID_ARGUMENT);
                String name = pair.substring(0, pos);
                String value = URLDecoder.decode(pair.substring(pos + 1), UTF_8);
                if (!name.matches("[A-Za-z][A-Za-z0-9]*")
                        || value.contains("&")
                        || value.contains("\uFFFD")
                        || fields.putIfAbsent(name, value) != null
                        || fields.size() > 128) {
                    throw new CommonException(INVALID_ARGUMENT);
                }
            }
            return fields;
        } catch (IllegalArgumentException malformed) {
            throw new CommonException(INVALID_ARGUMENT);
        }
    }

    Map<String, String> verify(Account account, byte[] body) {
        outsideTransaction();
        var fields = parse(body);
        match(fields, "version", "5.1.0");
        match(fields, "signMethod", "01");
        if (!"UTF-8".equalsIgnoreCase(fields.get("encoding"))) throw new CommonException(INVALID_ARGUMENT);
        match(fields, "merId", account.merId());
        match(fields, "accessType", "0");
        try (var file = Files.newInputStream(account.verificationCertificate())) {
            var certificate =
                    (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(file);
            certificate.checkValidity(Date.from(clock.instant()));
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(certificate);
            verifier.update(digest(fields));
            if (!verifier.verify(Base64.getDecoder().decode(fields.get("signature")))) {
                throw new CommonException(CHANNEL_SIGNATURE_INVALID);
            }
            return Map.copyOf(fields);
        } catch (Exception invalid) {
            throw new CommonException(CHANNEL_SIGNATURE_INVALID);
        }
    }
}
