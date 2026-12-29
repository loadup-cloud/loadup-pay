/*
 * Copyright (C) 2026 LoadUp Cloud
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
package io.github.loadup.cashier;

import io.github.loadup.cashier.client.CollectionFacade;
import io.github.loadup.cashier.client.error.CashierResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.request.query.IdQuery;
import io.github.loadup.commons.result.SuccessResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.Collections;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CollectionController {
    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final java.util.regex.Pattern STATE = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final CollectionFacade checkout;

    public CollectionController(CollectionFacade checkout) {
        this.checkout = checkout;
    }

    public record CheckoutCommand(
            @NotBlank @Size(max = 64) String merchantId,
            @Positive @Max(9999999999L) long amountMinor,
            @NotBlank @Pattern(regexp = "[0-9a-f]{32}") String nonce) {
        @Override
        public String toString() {
            return "CheckoutCommand[redacted]";
        }
    }

    @PostMapping("/api/collect/profile")
    @Operation(summary = "Read the public name and logo of an enrolled merchant")
    public SuccessResponse<CollectionFacade.Profile> profile(@Valid @RequestBody IdQuery query) {
        return SuccessResponse.of(checkout.profile(query.id()));
    }

    @PostMapping("/api/collect/checkout")
    @Operation(summary = "Create or replay a checkout for a positive amount in CNY fen")
    public SuccessResponse<String> checkout(@Valid @RequestBody CheckoutCommand command, HttpServletRequest request) {
        return SuccessResponse.of(checkout.checkout(
                command.merchantId(), command.amountMinor(), command.nonce(), authorization(request)));
    }

    private static CollectionFacade.WechatAuthorization authorization(HttpServletRequest request) {
        String code = single(request, "X-Wechat-Code", CODE);
        String state = single(request, "X-Wechat-State", STATE);
        if (code == null && state == null) return null;
        if (code == null || state == null) throw new CommonException(CashierResultCodeEnum.UNSUPPORTED_CAPABILITY);
        return new CollectionFacade.WechatAuthorization(code, state);
    }

    private static String single(HttpServletRequest request, String name, java.util.regex.Pattern pattern) {
        var values = Collections.list(request.getHeaders(name));
        if (values.isEmpty()) return null;
        if (values.size() != 1 || !pattern.matcher(values.getFirst()).matches()) {
            throw new CommonException(CashierResultCodeEnum.UNSUPPORTED_CAPABILITY);
        }
        return values.getFirst();
    }
}
