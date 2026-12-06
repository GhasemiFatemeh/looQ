package com.restroom.queue.config;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Forward only React route namespaces; never intercept API, documentation or assets. */
@Controller
public class SpaController {
    @GetMapping({"/", "/signin", "/signup", "/tv", "/panel", "/panel/{*path}"})
    public String index() {
        return "forward:/index.html";
    }
}
