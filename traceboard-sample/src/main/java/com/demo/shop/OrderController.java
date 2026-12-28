package com.demo.shop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class OrderController {

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final OrderService orderService;
    private final PricingService pricingService;

    public OrderController(OrderService orderService, PricingService pricingService) {
        this.orderService = orderService;
        this.pricingService = pricingService;
    }

    @GetMapping("/orders")
    public Map<String, Object> listOrders() {
        return orderService.listOrdersWithNPlusOne();
    }

    @GetMapping("/orders/{id}")
    public Map<String, Object> getOrder(@PathVariable long id) {
        return orderService.findOrderById(id);
    }

    @PostMapping("/coupons/apply")
    public ResponseEntity<Map<String, String>> applyExpiredCoupon() {
        pricingService.validateCoupon("WELCOME50");
        return ResponseEntity.unprocessableEntity()
                .body(Map.of("error", "Coupon WELCOME50 has expired"));
    }

    @PostMapping("/payments/charge/{orderId}")
    public Map<String, String> chargeOrder(@PathVariable long orderId) {
        log.info("Initiating payment capture for orderId={}", orderId);
        orderService.processCheckoutPayment(orderId);
        return Map.of("status", "charged");
    }
}
