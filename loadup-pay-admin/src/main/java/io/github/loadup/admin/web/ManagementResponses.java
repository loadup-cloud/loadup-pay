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
package io.github.loadup.admin.web;

import io.github.loadup.commons.enums.CommonResultCodeEnum;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.commons.result.PageResponse;
import io.github.loadup.commons.result.ResultCode;
import io.github.loadup.commons.result.ServiceResult;
import io.github.loadup.commons.result.SuccessResponse;
import io.github.loadup.components.http.HttpCallException;
import io.github.loadup.components.http.RemoteBusinessException;
import io.github.loadup.components.http.RemoteErrorMapper;
import io.github.loadup.components.http.ServiceInvoker;
import io.github.loadup.merchantcenter.client.error.CustomerResultCodeEnum;
import io.github.loadup.merchantcenter.client.error.MerchantResultCodeEnum;
import io.github.loadup.payment.client.error.PaymentResultCodeEnum;
import io.github.loadup.productcenter.client.error.ContractResultCodeEnum;
import io.github.loadup.productcenter.client.error.ProductResultCodeEnum;
import io.github.loadup.realtime.client.error.RealtimeResultCodeEnum;
import io.github.loadup.realtime.client.http.MerchantTradeQueryHttpService.TradePageReply;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
public class ManagementResponses {
    private static final RemoteErrorMapper MANAGEMENT_ERRORS = mapperOf(
            CommonResultCodeEnum.values(),
            MerchantResultCodeEnum.values(),
            PaymentResultCodeEnum.values(),
            CustomerResultCodeEnum.values(),
            ContractResultCodeEnum.values(),
            ProductResultCodeEnum.values(),
            RealtimeResultCodeEnum.values());
    private static final RemoteErrorMapper WEB_ERRORS =
            mapperOf(CommonResultCodeEnum.values(), RealtimeResultCodeEnum.values());

    public <T> PageResponse<T> tradePage(TradePageReply<T> reply) {
        if (reply == null || (reply.data() == null) != (reply.pageInfo() == null)) {
            throw new HttpCallException(HttpCallException.Kind.RESPONSE_DECODING);
        }
        try {
            var rows = ServiceInvoker.unwrap(
                    new ServiceResult<>(reply.result(), reply.data()), WEB_ERRORS, CommonResultCodeEnum.SYS_ERROR);
            return new PageResponse<>(reply.result(), rows, reply.pageInfo());
        } catch (RemoteBusinessException failure) {
            throw new CommonException(failure.getResultCode());
        }
    }

    public <T> T required(Supplier<ServiceResult<T>> request) {
        try {
            return ServiceInvoker.invoke(request, MANAGEMENT_ERRORS, CommonResultCodeEnum.SYS_ERROR);
        } catch (RemoteBusinessException failure) {
            throw new CommonException(failure.getResultCode());
        } catch (RuntimeException failure) {
            throw new CommonException(CommonResultCodeEnum.SYS_ERROR);
        }
    }

    public <T> T webRequired(Supplier<SuccessResponse<T>> request) {
        try {
            var response = request.get();
            if (response == null || response.result() == null) {
                throw new HttpCallException(HttpCallException.Kind.RESPONSE_DECODING);
            }
            return ServiceInvoker.unwrap(
                    new ServiceResult<>(response.result(), response.data()),
                    WEB_ERRORS,
                    CommonResultCodeEnum.SYS_ERROR);
        } catch (RemoteBusinessException failure) {
            throw new CommonException(failure.getResultCode());
        } catch (RuntimeException failure) {
            throw new CommonException(CommonResultCodeEnum.SYS_ERROR);
        }
    }

    private static RemoteErrorMapper mapperOf(ResultCode[]... groups) {
        Map<String, ResultCode> mappings = new HashMap<>();
        for (ResultCode[] group : groups) {
            for (ResultCode code : group) {
                if (!CommonResultCodeEnum.SUCCESS.getCode().equals(code.getCode())) {
                    mappings.putIfAbsent(code.getCode(), code);
                }
            }
        }
        return RemoteErrorMapper.of(mappings);
    }
}
