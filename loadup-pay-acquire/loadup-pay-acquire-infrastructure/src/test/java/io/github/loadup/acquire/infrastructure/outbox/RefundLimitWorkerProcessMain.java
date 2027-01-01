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
package io.github.loadup.acquire.infrastructure.outbox;

import io.github.loadup.acquire.infrastructure.client.AcquireLimitHttpConfiguration;
import io.github.loadup.commons.json.JsonUtil;
import io.github.loadup.components.database.id.IdGenerator;
import io.github.loadup.components.http.HttpProperties;
import io.github.loadup.components.http.HttpTemplate;
import io.github.loadup.components.serviceauth.autoconfigure.ServiceAuthAutoConfiguration;
import io.github.loadup.components.task.JdbcTaskRepository;
import io.github.loadup.components.task.TaskDispatcher;
import io.github.loadup.components.task.TaskHandler;
import io.github.loadup.components.task.TaskProperties;
import io.github.loadup.components.task.TaskWorker;
import io.github.loadup.limitcenter.client.http.LimitCenterHttpService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

public final class RefundLimitWorkerProcessMain {
    private RefundLimitWorkerProcessMain() {}

    public static void main(String[] args) throws Exception {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.application.name", "acquire");
        properties.put("loadup.security.service-auth.token-uri", requireEnv("F07_TOKEN_URI"));
        properties.put("loadup.security.service-auth.client-secret", requireEnv("F07_CLIENT_SECRET"));
        properties.put("loadup.security.service-auth.allow-insecure-http", "true");
        properties.put(
                "loadup.security.service-auth.registrations.limitcenter.scopes[0]",
                RefundLimitWorkerStub.REQUIRED_SCOPE);

        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("worker-process", properties));
        context.register(WorkerBeans.class, AcquireLimitHttpConfiguration.class, ServiceAuthAutoConfiguration.class);
        context.refresh();
        Runtime.getRuntime().addShutdownHook(new Thread(context::close, "f07-worker-shutdown"));
        TaskWorker worker = context.getBean(TaskWorker.class);
        if (!worker.isRunning()) {
            throw new IllegalStateException("TaskWorker did not auto-start");
        }
        System.in.read();
        context.close();
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing worker process environment: " + name);
        }
        return value;
    }

    private static Duration envDuration(String name) {
        return Duration.ofMillis(Long.parseLong(requireEnv(name)));
    }

    @Configuration(proxyBeanMethods = false)
    static class WorkerBeans {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        DataSource dataSource() {
            DriverManagerDataSource dataSource = new DriverManagerDataSource();
            dataSource.setDriverClassName("org.postgresql.Driver");
            dataSource.setUrl(requireEnv("F07_DB_URL"));
            dataSource.setSchema("loadup_acquire");
            dataSource.setUsername(requireEnv("F07_DB_USER"));
            String password = System.getenv("F07_DB_PASSWORD");
            dataSource.setPassword(password == null ? "" : password);
            return dataSource;
        }

        @Bean
        JdbcTransactionManager transactionManager(DataSource dataSource) {
            return new JdbcTransactionManager(dataSource);
        }

        @Bean
        IdGenerator idGenerator() {
            return () -> UUID.randomUUID().toString().replace("-", "");
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonUtil.customize(JsonMapper.builder()).build();
        }

        @Bean(destroyMethod = "close")
        SimpleMeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        RestClient.Builder restClientBuilder() {
            return RestClient.builder();
        }

        @Bean
        HttpProperties httpProperties() {
            URI baseUri = URI.create(requireEnv("F07_LIMIT_BASE_URI"));
            HttpProperties.Client target = new HttpProperties.Client(
                    baseUri,
                    true,
                    Duration.ofSeconds(30),
                    Duration.ofSeconds(30),
                    Duration.ofSeconds(30),
                    1,
                    1,
                    null,
                    null,
                    null,
                    null,
                    true,
                    null,
                    null,
                    null);
            return new HttpProperties(Map.of("limitcenter", target));
        }

        @Bean(destroyMethod = "close")
        HttpTemplate httpTemplate(HttpProperties properties, JsonMapper jsonMapper, SimpleMeterRegistry meterRegistry) {
            return new HttpTemplate(properties, RestClient::builder, jsonMapper, null, null, meterRegistry);
        }

        @Bean
        TaskProperties taskProperties() {
            TaskProperties properties = new TaskProperties();
            properties.setLease(envDuration("F07_LEASE_MS"));
            properties.setRetryDelay(envDuration("F07_RETRY_MS"));
            properties.setPollInterval(envDuration("F07_POLL_MS"));
            return properties;
        }

        @Bean
        JdbcTaskRepository taskRepository(
                DataSource dataSource,
                JdbcTransactionManager transactionManager,
                TaskProperties properties,
                IdGenerator idGenerator) {
            return new JdbcTaskRepository(dataSource, transactionManager, properties, idGenerator);
        }

        @Bean
        TaskHandler restoreRefundLimit(
                LimitCenterHttpService limitCenterHttpService, HttpTemplate httpTemplate, Clock clock) {
            return new RefundBusinessTaskConfiguration()
                    .restoreRefundLimit(limitCenterHttpService, httpTemplate, clock);
        }

        @Bean
        TaskDispatcher taskDispatcher(
                JdbcTaskRepository repository, TaskProperties properties, TaskHandler restoreRefundLimit) {
            return new TaskDispatcher(repository, properties, List.of(restoreRefundLimit), null);
        }

        @Bean
        TaskWorker taskWorker(TaskDispatcher dispatcher, TaskProperties properties) {
            return new TaskWorker(dispatcher, properties);
        }
    }
}
