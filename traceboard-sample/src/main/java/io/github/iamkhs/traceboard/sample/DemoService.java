package io.github.iamkhs.traceboard.sample;

import org.springframework.stereotype.Service;

@Service
public class DemoService {

    public String fastOp() {
        return "ok";
    }

    public String slowOp() {
        try {
            Thread.sleep(550L);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return "slow-complete";
    }
}
