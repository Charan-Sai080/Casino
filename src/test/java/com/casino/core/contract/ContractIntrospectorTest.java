package com.casino.core.contract;

import com.casino.core.CasinoCoreApplication;
import com.casino.core.event.OutboxEvent;
import com.casino.core.event.OutboxEventRepository;
import com.casino.core.event.OutboxStatus;
import com.casino.core.event.worker.AuditLogRepository;
import com.casino.core.event.worker.DeadLetterEventRepository;
import com.casino.core.event.worker.PlayerStatsRepository;
import com.casino.core.event.worker.ProcessedEventRepository;
import com.casino.core.fairness.GameSeedRepository;
import com.casino.core.game.blackjack.BlackjackRoundRepository;
import com.casino.core.game.dice.DiceBetRepository;
import com.casino.core.repository.AccountRepository;
import com.casino.core.repository.WalletTransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageMappingInfo;
import org.springframework.messaging.simp.annotation.support.SimpAnnotationMethodMessageHandler;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextBeforeModesTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.SessionAttribute;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Deterministic runtime introspector that queries Spring MVC's {@link RequestMappingHandlerMapping},
 * Spring STOMP's {@link SimpAnnotationMethodMessageHandler}, and registered {@link OncePerRequestFilter}s
 * to emit an exact machine-verified API &amp; data-exchange contract under {@code docs/}.
 */
@SpringBootTest(
        classes = CasinoCoreApplication.class,
        properties = {
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.session.SessionAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration",
                "spring.cache.type=simple",
                "casino.events.outbox.scheduler-enabled=false",
                "casino.events.rabbitmq.enabled=false"
        }
)
@Import(ContractIntrospectorTest.StubConfig.class)
@TestExecutionListeners(
        listeners = {
                DependencyInjectionTestExecutionListener.class,
                DirtiesContextBeforeModesTestExecutionListener.class,
                DirtiesContextTestExecutionListener.class
        },
        mergeMode = TestExecutionListeners.MergeMode.REPLACE_DEFAULTS
)
class ContractIntrospectorTest {

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Autowired
    private SimpAnnotationMethodMessageHandler stompHandlerMapping;

    @Autowired
    private List<OncePerRequestFilter> servletFilters;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void inspectAndExportContract() throws Exception {
        List<Map<String, Object>> filters = inspectFilters();
        List<Map<String, Object>> httpEndpoints = inspectHttpEndpoints();
        List<Map<String, Object>> stompHandlers = inspectStompHandlers();
        Map<String, Object> schemas = inspectSchemas(httpEndpoints, stompHandlers);

        assertFalse(httpEndpoints.isEmpty(), "Expected HTTP endpoints to be discovered");
        assertFalse(stompHandlers.isEmpty(), "Expected STOMP handlers to be discovered");

        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("service", "CasinoCore");
        contract.put("httpEndpointCount", httpEndpoints.size());
        contract.put("stompHandlerCount", stompHandlers.size());
        contract.put("filters", filters);
        contract.put("httpEndpoints", httpEndpoints);
        contract.put("stompHandlers", stompHandlers);
        contract.put("schemas", schemas);

        ObjectMapper prettyMapper = objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
        String json = prettyMapper.writeValueAsString(contract);
        String markdown = renderMarkdown(contract);

        Path docsDir = Path.of("docs");
        Files.createDirectories(docsDir);
        Files.writeString(docsDir.resolve("api-contract.generated.json"), json + System.lineSeparator());
        Files.writeString(docsDir.resolve("api-contract.generated.md"), markdown);

        System.out.println("=== CONTRACT_INTROSPECTOR_SUMMARY ===");
        System.out.println("Filters: " + filters.size() + ", HTTP Endpoints: " + httpEndpoints.size() + ", STOMP Handlers: " + stompHandlers.size() + ", DTO Schemas: " + schemas.size());
        for (Map<String, Object> ep : httpEndpoints) {
            System.out.println("  HTTP " + ep.get("methods") + " " + ep.get("paths") + " -> " + ep.get("handler"));
        }
        for (Map<String, Object> ws : stompHandlers) {
            System.out.println("  STOMP " + ws.get("destinations") + " -> " + ws.get("handler"));
        }
    }

    private List<Map<String, Object>> inspectFilters() {
        return servletFilters.stream()
                .filter(f -> f.getClass().getPackageName().startsWith("com.casino.core"))
                .sorted(Comparator.comparingInt(f -> (f instanceof Ordered o) ? o.getOrder() : Ordered.LOWEST_PRECEDENCE))
                .map(f -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", f.getClass().getSimpleName());
                    m.put("order", (f instanceof Ordered o) ? o.getOrder() : Ordered.LOWEST_PRECEDENCE);
                    return m;
                })
                .toList();
    }

    private List<Map<String, Object>> inspectHttpEndpoints() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : requestMappingHandlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod hm = entry.getValue();
            if (!hm.getBeanType().getPackageName().startsWith("com.casino.core")) {
                continue;
            }
            RequestMappingInfo info = entry.getKey();
            Set<String> paths = new TreeSet<>(info.getPatternValues());
            List<String> methods = info.getMethodsCondition().getMethods().stream()
                    .map(Enum::name)
                    .sorted()
                    .toList();

            Map<String, Object> ep = new LinkedHashMap<>();
            ep.put("methods", methods);
            ep.put("paths", paths);
            ep.put("handler", hm.getBeanType().getSimpleName() + "." + hm.getMethod().getName());
            ep.put("parameters", inspectMethodParameters(hm));
            ep.put("responseType", formatType(hm.getMethod().getGenericReturnType()));
            list.add(ep);
        }
        list.sort(Comparator.comparing((Map<String, Object> m) -> m.get("paths").toString())
                .thenComparing(m -> m.get("methods").toString()));
        return list;
    }

    private List<Map<String, Object>> inspectStompHandlers() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<SimpMessageMappingInfo, org.springframework.messaging.handler.HandlerMethod> entry : stompHandlerMapping.getHandlerMethods().entrySet()) {
            org.springframework.messaging.handler.HandlerMethod hm = entry.getValue();
            if (!hm.getBeanType().getPackageName().startsWith("com.casino.core")) {
                continue;
            }
            if (AnnotationUtils.findAnnotation(hm.getMethod(), MessageMapping.class) == null) {
                continue;
            }
            SimpMessageMappingInfo info = entry.getKey();
            Set<String> destinations = info.getDestinationConditions().getPatterns();

            Map<String, Object> ws = new LinkedHashMap<>();
            ws.put("destinations", new TreeSet<>(destinations));
            ws.put("handler", hm.getBeanType().getSimpleName() + "." + hm.getMethod().getName());
            ws.put("parameters", inspectMethodParameters(hm.getMethodParameters()));
            list.add(ws);
        }
        list.sort(Comparator.comparing(m -> m.get("destinations").toString()));
        return list;
    }

    private List<Map<String, Object>> inspectMethodParameters(HandlerMethod hm) {
        return inspectMethodParameters(hm.getMethodParameters());
    }

    private List<Map<String, Object>> inspectMethodParameters(MethodParameter[] methodParameters) {
        List<Map<String, Object>> params = new ArrayList<>();
        for (MethodParameter mp : methodParameters) {
            Map<String, Object> p = new LinkedHashMap<>();
            RequestHeader rh = mp.getParameterAnnotation(RequestHeader.class);
            RequestParam rp = mp.getParameterAnnotation(RequestParam.class);
            PathVariable pv = mp.getParameterAnnotation(PathVariable.class);
            SessionAttribute sa = mp.getParameterAnnotation(SessionAttribute.class);
            RequestBody rb = mp.getParameterAnnotation(RequestBody.class);
            Payload pl = mp.getParameterAnnotation(Payload.class);
            Header sh = mp.getParameterAnnotation(Header.class);

            if (rh != null) {
                p.put("kind", "header");
                p.put("name", !rh.value().isEmpty() ? rh.value() : rh.name());
                p.put("required", rh.required());
            } else if (rp != null) {
                p.put("kind", "query");
                p.put("name", !rp.value().isEmpty() ? rp.value() : (!rp.name().isEmpty() ? rp.name() : mp.getParameterName()));
                p.put("required", rp.required());
                if (!org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE.equals(rp.defaultValue())) {
                    p.put("defaultValue", rp.defaultValue());
                }
            } else if (pv != null) {
                p.put("kind", "path");
                p.put("name", !pv.value().isEmpty() ? pv.value() : mp.getParameterName());
            } else if (sa != null) {
                p.put("kind", "session");
                p.put("name", !sa.name().isEmpty() ? sa.name() : sa.value());
                p.put("required", sa.required());
            } else if (rb != null) {
                p.put("kind", "body");
                p.put("required", rb.required());
            } else if (pl != null) {
                p.put("kind", "stompPayload");
                p.put("required", pl.required());
            } else if (sh != null) {
                p.put("kind", "stompHeader");
                p.put("name", !sh.value().isEmpty() ? sh.value() : sh.name());
                p.put("required", sh.required());
            } else {
                continue;
            }
            p.put("type", formatType(mp.getGenericParameterType()));
            params.add(p);
        }
        return params;
    }

    private Map<String, Object> inspectSchemas(List<Map<String, Object>> httpEndpoints, List<Map<String, Object>> stompHandlers) {
        Map<String, Class<?>> discovered = new LinkedHashMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : requestMappingHandlerMapping.getHandlerMethods().entrySet()) {
            HandlerMethod hm = entry.getValue();
            if (!hm.getBeanType().getPackageName().startsWith("com.casino.core")) {
                continue;
            }
            collectTypes(hm.getMethod().getGenericReturnType(), discovered);
            for (MethodParameter mp : hm.getMethodParameters()) {
                collectTypes(mp.getGenericParameterType(), discovered);
            }
        }
        for (Map.Entry<SimpMessageMappingInfo, org.springframework.messaging.handler.HandlerMethod> entry : stompHandlerMapping.getHandlerMethods().entrySet()) {
            org.springframework.messaging.handler.HandlerMethod hm = entry.getValue();
            if (!hm.getBeanType().getPackageName().startsWith("com.casino.core")) {
                continue;
            }
            for (MethodParameter mp : hm.getMethodParameters()) {
                collectTypes(mp.getGenericParameterType(), discovered);
            }
        }

        Map<String, Object> schemas = new LinkedHashMap<>();
        discovered.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> schemas.put(e.getKey(), describeClass(e.getValue())));
        return schemas;
    }

    private void collectTypes(Type type, Map<String, Class<?>> discovered) {
        if (type instanceof ParameterizedType pt) {
            collectTypes(pt.getRawType(), discovered);
            for (Type arg : pt.getActualTypeArguments()) {
                collectTypes(arg, discovered);
            }
            return;
        }
        if (type instanceof Class<?> clazz) {
            if (!clazz.getPackageName().startsWith("com.casino.core")) {
                return;
            }
            if (discovered.containsKey(clazz.getSimpleName())) {
                return;
            }
            discovered.put(clazz.getSimpleName(), clazz);
            if (clazz.isRecord()) {
                for (RecordComponent rc : clazz.getRecordComponents()) {
                    collectTypes(rc.getGenericType(), discovered);
                }
            } else if (!clazz.isEnum()) {
                for (Field f : clazz.getDeclaredFields()) {
                    collectTypes(f.getGenericType(), discovered);
                }
            }
        }
    }

    private Map<String, Object> describeClass(Class<?> clazz) {
        Map<String, Object> desc = new LinkedHashMap<>();
        if (clazz.isEnum()) {
            desc.put("kind", "enum");
            desc.put("values", Arrays.stream(clazz.getEnumConstants()).map(Object::toString).toList());
            return desc;
        }
        desc.put("kind", clazz.isRecord() ? "record" : "class");
        List<Map<String, Object>> fields = new ArrayList<>();
        if (clazz.isRecord()) {
            for (RecordComponent rc : clazz.getRecordComponents()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", rc.getName());
                f.put("type", formatType(rc.getGenericType()));
                List<String> constraints = extractConstraints(rc.getAnnotations());
                if (!constraints.isEmpty()) {
                    f.put("constraints", constraints);
                }
                fields.add(f);
            }
        } else {
            for (Field field : clazz.getDeclaredFields()) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", field.getName());
                f.put("type", formatType(field.getGenericType()));
                List<String> constraints = extractConstraints(field.getAnnotations());
                if (!constraints.isEmpty()) {
                    f.put("constraints", constraints);
                }
                fields.add(f);
            }
        }
        desc.put("fields", fields);
        return desc;
    }

    private List<String> extractConstraints(Annotation[] annotations) {
        List<String> list = new ArrayList<>();
        for (Annotation a : annotations) {
            if (a instanceof NotNull) list.add("@NotNull");
            else if (a instanceof NotBlank) list.add("@NotBlank");
            else if (a instanceof Positive) list.add("@Positive");
            else if (a instanceof DecimalMin d) list.add("@DecimalMin(" + d.value() + ")");
            else if (a instanceof DecimalMax d) list.add("@DecimalMax(" + d.value() + ")");
            else if (a instanceof Digits d) list.add("@Digits(integer=" + d.integer() + ",fraction=" + d.fraction() + ")");
            else if (a instanceof Size s) list.add("@Size(min=" + s.min() + ",max=" + s.max() + ")");
        }
        return list;
    }

    private String formatType(Type type) {
        if (type instanceof ParameterizedType pt) {
            String raw = formatType(pt.getRawType());
            String args = Arrays.stream(pt.getActualTypeArguments()).map(this::formatType).reduce((a, b) -> a + ", " + b).orElse("");
            return raw + "<" + args + ">";
        }
        if (type instanceof Class<?> clazz) {
            return clazz.getSimpleName();
        }
        return type.getTypeName();
    }

    @SuppressWarnings("unchecked")
    private String renderMarkdown(Map<String, Object> contract) {
        StringBuilder sb = new StringBuilder();
        sb.append("# CasinoCore Generated API & Data-Exchange Contract\n\n");
        sb.append("_Generated deterministically from live Spring MVC, STOMP, and Servlet Filter registries._\n\n");

        sb.append("## 1. Registered Security & Observability Filters\n");
        for (Map<String, Object> f : (List<Map<String, Object>>) contract.get("filters")) {
            sb.append("- `").append(f.get("name")).append("` (order `").append(f.get("order")).append("`)\n");
        }

        sb.append("\n## 2. REST Endpoints (").append(contract.get("httpEndpointCount")).append(")\n\n");
        sb.append("| Methods | Path | Handler | Parameters | Response |\n| :--- | :--- | :--- | :--- | :--- |\n");
        for (Map<String, Object> ep : (List<Map<String, Object>>) contract.get("httpEndpoints")) {
            sb.append("| `").append(ep.get("methods")).append("` | `").append(ep.get("paths")).append("` | `")
                    .append(ep.get("handler")).append("` | `").append(ep.get("parameters")).append("` | `")
                    .append(ep.get("responseType")).append("` |\n");
        }

        sb.append("\n## 3. STOMP WebSocket Handlers (").append(contract.get("stompHandlerCount")).append(")\n\n");
        sb.append("| Destination (`/app/...`) | Handler | Parameters |\n| :--- | :--- | :--- |\n");
        for (Map<String, Object> ws : (List<Map<String, Object>>) contract.get("stompHandlers")) {
            sb.append("| `").append(ws.get("destinations")).append("` | `").append(ws.get("handler"))
                    .append("` | `").append(ws.get("parameters")).append("` |\n");
        }

        sb.append("\n## 4. DTO & Enum Schemas\n\n");
        Map<String, Object> schemas = (Map<String, Object>) contract.get("schemas");
        for (Map.Entry<String, Object> entry : schemas.entrySet()) {
            Map<String, Object> desc = (Map<String, Object>) entry.getValue();
            sb.append("### `").append(entry.getKey()).append("` (").append(desc.get("kind")).append(")\n");
            if ("enum".equals(desc.get("kind"))) {
                sb.append("- Values: `").append(desc.get("values")).append("`\n\n");
            } else {
                for (Map<String, Object> f : (List<Map<String, Object>>) desc.get("fields")) {
                    sb.append("- `").append(f.get("name")).append("`: `").append(f.get("type")).append("`");
                    if (f.containsKey("constraints")) {
                        sb.append(" ").append(f.get("constraints"));
                    }
                    sb.append("\n");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    @TestConfiguration
    static class StubConfig {
        @Bean AccountRepository accountRepository() { return stubRepo(AccountRepository.class); }
        @Bean WalletTransactionRepository walletTransactionRepository() { return stubRepo(WalletTransactionRepository.class); }
        @Bean GameSeedRepository gameSeedRepository() { return stubRepo(GameSeedRepository.class); }
        @Bean DiceBetRepository diceBetRepository() { return stubRepo(DiceBetRepository.class); }
        @Bean BlackjackRoundRepository blackjackRoundRepository() { return stubRepo(BlackjackRoundRepository.class); }
        @Bean OutboxEventRepository outboxEventRepository() { return stubRepo(OutboxEventRepository.class); }
        @Bean ProcessedEventRepository processedEventRepository() { return stubRepo(ProcessedEventRepository.class); }
        @Bean AuditLogRepository auditLogRepository() { return stubRepo(AuditLogRepository.class); }
        @Bean DeadLetterEventRepository deadLetterEventRepository() { return stubRepo(DeadLetterEventRepository.class); }
        @Bean PlayerStatsRepository playerStatsRepository() { return stubRepo(PlayerStatsRepository.class); }

        @Bean
        StringRedisTemplate stringRedisTemplate() {
            return new StringRedisTemplate() {
                @Override public void afterPropertiesSet() {}
            };
        }

        @Bean
        RedisConnectionFactory redisConnectionFactory() {
            return (RedisConnectionFactory) Proxy.newProxyInstance(
                    RedisConnectionFactory.class.getClassLoader(),
                    new Class<?>[]{RedisConnectionFactory.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StubRedisConnectionFactory";
                        default -> null;
                    }
            );
        }

        @Bean
        PlatformTransactionManager platformTransactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
                @Override protected void doCommit(DefaultTransactionStatus status) {}
                @Override protected void doRollback(DefaultTransactionStatus status) {}
            };
        }

        @SuppressWarnings("unchecked")
        private static <T> T stubRepo(Class<T> iface) {
            return (T) Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    (proxy, method, args) -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == Optional.class) return Optional.empty();
                        if (rt == List.class) return List.of();
                        if (rt == boolean.class || rt == Boolean.class) return false;
                        if (rt == long.class || rt == Long.class) return 0L;
                        if (rt == int.class || rt == Integer.class) return 0;
                        return null;
                    }
            );
        }
    }
}
