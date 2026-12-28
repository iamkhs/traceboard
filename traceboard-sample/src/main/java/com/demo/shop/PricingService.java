package com.demo.shop;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

@Service
public class PricingService {

    private static final Logger log = LoggerFactory.getLogger(PricingService.class);

    public BigDecimal recalculateTotals(List<Map<String, Object>> items) {
        sleepQuietly(180L);
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> item : items) {
            Number price = (Number) item.get("PRICE");
            if (price != null) {
                total = total.add(BigDecimal.valueOf(price.doubleValue()));
            }
        }
        log.debug("Recalculated order batch totals across {} items", items.size());
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    public void validateCoupon(String code) {
        sleepQuietly(65L);
        log.warn("Coupon code '{}' is expired for checkout session", code);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
