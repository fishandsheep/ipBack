package com.ipback;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class IpController {

    /** 实例名（环境变量 APP_NAME），用于观察负载均衡轮询到哪个实例 */
    @Value("${app.name:unknown}")
    private String appName;

    @GetMapping("/api/ip")
    public Map<String, String> getIp(HttpServletRequest request) {
        Map<String, String> result = new LinkedHashMap<>();
        result.put("Served-By", appName);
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
