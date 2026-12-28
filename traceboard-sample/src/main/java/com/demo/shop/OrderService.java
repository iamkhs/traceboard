package com.demo.shop;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final JdbcTemplate jdbcTemplate;
    private final PricingService pricingService;

    public OrderService(JdbcTemplate jdbcTemplate, PricingService pricingService) {
        this.jdbcTemplate = jdbcTemplate;
        this.pricingService = pricingService;
    }

    @PostConstruct
    void initSchema() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS orders (
                    id BIGINT PRIMARY KEY,
                    customer_name VARCHAR(100) NOT NULL,
                    status VARCHAR(32) NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS order_items (
                    id BIGINT PRIMARY KEY,
                    order_id BIGINT NOT NULL,
                    sku VARCHAR(64) NOT NULL,
                    price DECIMAL(10, 2) NOT NULL
                )
                """);

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        long itemId = 1L;
        for (long orderId = 1L; orderId <= 18L; orderId++) {
            jdbcTemplate.update(
                    "INSERT INTO orders (id, customer_name, status) VALUES (?, ?, ?)",
                    orderId, "Customer-" + orderId, orderId % 5 == 0 ? "PENDING" : "PAID"
            );
            for (int j = 0; j < 2; j++) {
                jdbcTemplate.update(
                        "INSERT INTO order_items (id, order_id, sku, price) VALUES (?, ?, ?, ?)",
                        itemId++, orderId, "SKU-" + (100 + orderId + j), BigDecimal.valueOf(19.99 + j * 15)
                );
            }
        }
    }

    public Map<String, Object> findOrderById(long id) {
        Map<String, Object> order = jdbcTemplate.queryForMap(
                "SELECT id, customer_name, status FROM orders WHERE id = ?", id);
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT id, sku, price FROM order_items WHERE order_id = ?", id);
        Map<String, Object> out = new LinkedHashMap<>(order);
        out.put("items", items);
        return out;
    }

    /**
     * Intentionally demonstrates an N+1 query pattern + slow service span
     * so Traceboard highlights dbMs, appMs, sqlCount, and nPlusOneSuspected.
     */
    public Map<String, Object> listOrdersWithNPlusOne() {
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT id, customer_name, status FROM orders ORDER BY id");

        List<Map<String, Object>> allItems = new ArrayList<>();
        for (Map<String, Object> order : orders) {
            long orderId = ((Number) order.get("ID")).longValue();
            List<Map<String, Object>> items = jdbcTemplate.queryForList(
                    "SELECT id, sku, price FROM order_items WHERE order_id = ? ORDER BY id", orderId);
            allItems.addAll(items);
            sleepQuietly(22L);
        }

        BigDecimal grandTotal = pricingService.recalculateTotals(allItems);
        log.info("Loaded {} orders ({} line items) with grandTotal={}", orders.size(), allItems.size(), grandTotal);
        return Map.of("orderCount", orders.size(), "itemCount", allItems.size(), "grandTotal", grandTotal);
    }

    public void processCheckoutPayment(long orderId) {
        jdbcTemplate.queryForMap("SELECT id, customer_name, status FROM orders WHERE id = ?", orderId);
        pricingService.validateCoupon("SPRING2026");
        log.error("Payment gateway timed out while charging orderId={} after 3000ms", orderId);
        throw new IllegalStateException("Upstream Stripe gateway timeout for order #" + orderId + " (HTTP 504)");
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
