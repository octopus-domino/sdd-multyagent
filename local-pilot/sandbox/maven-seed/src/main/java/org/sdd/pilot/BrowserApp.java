package org.sdd.pilot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class BrowserApp {
    public static void main(String[] args) {
        SpringApplication.run(BrowserApp.class, args);
    }
    @GetMapping("/probe")
    public String probe() {
        return "7";
    }
}
