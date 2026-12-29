package com.barofarm.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.lifecycle.Startables;

class OrderCancellationIntegrationTest {
    private final String buyer = UUID.randomUUID().toString();
    private final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
        .withUsername("root").withDatabaseName("baro_payment");
    private final ConfluentKafkaContainer kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.0");
    private final List<Process> apps = new ArrayList<>();

    @Test
    @DisplayName("주문 취소 API 한 번으로 Kafka를 통해 전액 환불과 재고 복원이 완료된다")
    void cancelPaidOrder() throws Exception {
        try (var database = mysql; var broker = kafka) {
            Startables.deepStart(database, broker).join();
            var sql = new JdbcTemplate(new DriverManagerDataSource(jdbc("payment"), mysql.getUsername(), mysql.getPassword()));
            sql.execute("CREATE DATABASE baro_product");
            sql.execute("CREATE DATABASE baro_order");
            try {
                Path productLog = launch("product");
                try (var payment = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PaymentApplication.class)
                    .run(args("payment", "--payment.toss.secret-key=test_only"))) {
                    var toss = MockRestServiceServer.bindTo(payment.getBean(RestTemplate.class)).build();
                    String productUrl = serverUrl(productLog);
                    String orderUrl = serverUrl(launch("order", "--PRODUCT_SERVICE_URL=" + productUrl));
                    verifyCancellation(sql, toss, api(productUrl), api(orderUrl),
                        api("http://127.0.0.1:" + payment.getWebServer().getPort()));
                }
            } finally {
                apps.forEach(Process::destroy);
                for (Process app : apps) {
                    if (!app.waitFor(10, TimeUnit.SECONDS)) {
                        app.destroyForcibly().waitFor();
                    }
                }
            }
        }
    }

    private void verifyCancellation(JdbcTemplate sql, MockRestServiceServer toss, RestClient products,
                                    RestClient orders, RestClient payments) {
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
            assertThat(catalog(products).size()).isPositive());
        JsonNode product = catalog(products).get(0);
        JsonNode stock = product.required("inventories").get(0);
        String inventoryId = stock.required("inventoryId").asText();
        long initial = stock.required("quantity").asLong();
        long price = product.required("price").asLong();
        Map<String, Object> item = Map.of("productId", product.required("productId"), "productName", product.required("name"),
            "categoryCode", product.required("categoryCode"), "sellerId", product.required("sellerId"),
            "inventoryId", inventoryId, "quantity", 1, "unitPrice", price);
        JsonNode order = orders.post().uri("/orders").header("Idempotency-Key", UUID.randomUUID().toString())
            .body(Map.of("receiverName", "구매자", "phone", "01012345678", "email", "buyer@example.com",
                "zipCode", "01234", "address", "서울", "addressDetail", "101호", "items", List.of(item)))
            .retrieve().body(JsonNode.class).required("data");
        String id = order.required("orderId").asText();
        assertThat(order.required("totalAmount").asLong()).isEqualTo(price);
        assertStock(sql, inventoryId, initial, 1);

        String key = "test_" + id;
        String response = """
            {"paymentKey":"%s","orderId":"%s","totalAmount":%d,"method":"CARD","status":"%s","cancels":[]}
            """;
        String base = "https://api.tosspayments.com/v1/payments/";
        toss.expect(requestTo(base + "confirm")).andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(response.formatted(key, id, price, "DONE"), MediaType.APPLICATION_JSON));
        toss.expect(requestTo(base + key + "/cancel")).andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(response.formatted(key, id, price, "CANCELED"), MediaType.APPLICATION_JSON));
        payments.post().uri("/payments/toss/confirm").body(Map.of("paymentKey", key, "orderId", id, "amount", price))
            .retrieve().toBodilessEntity();
        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            assertStates(sql, id, "CONFIRMED", "CONFIRMED");
            assertStock(sql, inventoryId, initial - 1, 0);
        });

        orders.post().uri("/orders/{id}/cancel", id).retrieve().toBodilessEntity();

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            assertStates(sql, id, "CANCELED", "REFUNDED");
            assertStock(sql, inventoryId, initial, 0);
            assertThat(sql.queryForList("""
                SELECT topic FROM baro_order.order_outbox_event WHERE status = 'SENT'
                UNION ALL SELECT topic FROM baro_payment.payment_outbox_event WHERE status = 'SENT'
                UNION ALL SELECT topic FROM baro_product.inventory_outbox_event WHERE status = 'SENT'
                """, String.class)).containsExactlyInAnyOrder("payment-confirmed", "inventory-confirmed",
                    "order-confirmed", "order-cancel-requested", "payment-canceled", "inventory-canceled", "order-canceled");
        });
        toss.verify();
    }

    private void assertStates(JdbcTemplate sql, String id, String order, String payment) {
        assertThat(sql.queryForObject("SELECT status FROM baro_order.orders WHERE id = UUID_TO_BIN(?)",
            String.class, id)).as("주문").isEqualTo(order);
        assertThat(sql.queryForObject("SELECT status FROM payment WHERE order_id = UUID_TO_BIN(?)",
            String.class, id)).as("결제").isEqualTo(payment);
    }

    private void assertStock(JdbcTemplate sql, String inventoryId, long quantity, long reserved) {
        assertThat(sql.queryForMap("SELECT quantity, reserved_quantity FROM baro_product.inventory WHERE id = UUID_TO_BIN(?)",
            inventoryId)).containsEntry("quantity", quantity).containsEntry("reserved_quantity", reserved);
    }

    private JsonNode catalog(RestClient client) {
        return client.get().uri("/products").retrieve().body(JsonNode.class).required("data");
    }

    private RestClient api(String url) {
        return RestClient.builder().baseUrl(url + "/api/v1").defaultHeader("X-User-Id", buyer).build();
    }

    private String jdbc(String service) {
        return mysql.getJdbcUrl().replace("/baro_payment", "/baro_" + service)
            + "?useSSL=false&allowPublicKeyRetrieval=true";
    }

    private String[] args(String service, String... overrides) {
        var args = new ArrayList<>(List.of("--spring.profiles.active=test", "--server.address=127.0.0.1",
            "--server.port=0", "--spring.datasource.url=" + jdbc(service), "--spring.datasource.username=" + mysql.getUsername(),
            "--spring.datasource.password=" + mysql.getPassword(), "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
            "--logging.level.root=WARN",
            "--logging.level.org.springframework.boot.web.embedded.tomcat.TomcatWebServer=INFO"));
        args.addAll(List.of(overrides));
        return args.toArray(String[]::new);
    }

    private Path launch(String service, String... overrides) throws IOException {
        Path logs = Files.createDirectories(Path.of("build", "integrationTest"));
        Path log = logs.resolve(service + ".log");
        var command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow(),
            "-Xmx384m", "-XX:ActiveProcessorCount=2", "-jar", System.getProperty(service + ".jar")));
        command.addAll(List.of(args(service, overrides)));
        apps.add(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start());
        return log;
    }

    private String serverUrl(Path log) {
        var port = Pattern.compile("Tomcat started on port (\\d+)");
        return await().atMost(Duration.ofMinutes(3)).failFast("앱 실행 실패: " + log,
            () -> apps.stream().anyMatch(app -> !app.isAlive())).until(() -> {
                var match = port.matcher(Files.readString(log));
                return match.find() ? "http://127.0.0.1:" + match.group(1) : null;
            }, java.util.Objects::nonNull);
    }
}
