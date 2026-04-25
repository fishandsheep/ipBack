package com.ipback;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class IpController {

    @GetMapping("/api/ip")
    public Map<String, String> getIp(HttpServletRequest request) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("X-Forwarded-For", header(request, "X-Forwarded-For"));
        result.put("X-Real-IP", header(request, "X-Real-IP"));
        result.put("Proxy-Client-IP", header(request, "Proxy-Client-IP"));
        result.put("WL-Proxy-Client-IP", header(request, "WL-Proxy-Client-IP"));
        result.put("RemoteAddr", request.getRemoteAddr());
        return result;
    }

    private String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value != null ? value : "";
    }
}
