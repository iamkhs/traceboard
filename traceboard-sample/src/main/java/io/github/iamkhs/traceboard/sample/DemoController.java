package io.github.iamkhs.traceboard.sample;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/demo")
public class DemoController {

    private final DemoService demoService;

    public DemoController(DemoService demoService) {
        this.demoService = demoService;
    }

    @GetMapping("/fast")
    public Map<String, String> fast() {
        return Map.of("result", demoService.fastOp());
    }

    @GetMapping("/slow")
    public Map<String, String> slow() {
        return Map.of("result", demoService.slowOp());
    }
}
