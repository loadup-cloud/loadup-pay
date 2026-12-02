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
package io.github.loadup.acquire.app.service;

import static io.github.loadup.acquire.app.service.CheckoutFixtures.NOW;
import static io.github.loadup.acquire.app.service.CheckoutFixtures.UnitTransactions;
import static io.github.loadup.acquire.client.error.AcquireResultCodeEnum.INVALID_STATE;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import io.github.loadup.acquire.domain.model.AcquireOrder;
import io.github.loadup.commons.error.CommonException;
import io.github.loadup.components.task.TaskSubmission;
import io.github.loadup.components.task.TaskTemplate;
import io.github.loadup.contracts.commercial.terms.UnpaidOrderAction;
import io.github.loadup.contracts.event.acquire.AcquireOrderState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

class OrderDeadlineTasksTest {
    final TaskTemplate nativeTasks = mock(TaskTemplate.class);
    final OrderDeadlineTasks tasks = new OrderDeadlineTasks(nativeTasks);
    final UnitTransactions manager = new UnitTransactions();
    final OrderCreationTransactions transactions = new OrderCreationTransactions(manager);
    final AcquireOrder order = CheckoutFixtures.order(
                    AcquireOrderState.INIT, UnpaidOrderAction.CLOSE, NOW.plusMinutes(10))
            .order();

    @Test
    void initialAndExtendedDeadlinesHaveSeparateNativeBusinessKeys() {
        transactions.writeLocal(() -> {
            tasks.register(order, 1L);
            return true;
        });
        var extended = order.extend(NOW.plusMinutes(15), order.orderDueAt(), true, 3600L, NOW);
        transactions.writeLocal(() -> {
            tasks.register(extended, 2L);
            return true;
        });
        verify(nativeTasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(OrderDeadlineTasks.TYPE, "order.1", order.orderDueAt())));
        verify(nativeTasks)
                .submit(ArgumentMatchers.eq(
                        TaskSubmission.scheduled(OrderDeadlineTasks.TYPE, "order.2", extended.orderDueAt())));
        verifyNoMoreInteractions(nativeTasks);
    }

    @Test
    void registrationRequiresTheOriginalWriteTransactionAndPositiveDeadlineVersion() {
        assertSame(
                INVALID_STATE,
                assertThrows(CommonException.class, () -> tasks.register(order, 1L))
                        .getResultCode());
        assertSame(
                INVALID_STATE,
                assertThrows(
                                CommonException.class,
                                () -> transactions.writeLocal(() -> {
                                    tasks.register(order, 0L);
                                    return true;
                                }))
                        .getResultCode());
        verifyNoInteractions(nativeTasks);
    }
}
