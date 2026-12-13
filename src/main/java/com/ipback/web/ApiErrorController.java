package com.ipback.web;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 极简错误响应：不泄露异常细节；/api/* 返回 JSON，其余返回纯文本。
 * 404 附上可用端点提示（对脚本用户友好）。
 */
@RestController
public class ApiErrorController implements ErrorController {

    private static final String ENDPOINTS = "GET / · GET /ip · GET /api/ip";

    @RequestMapping("/error")
    public ResponseEntity<Object> error(HttpServletRequest request) {
        int status = status(request);
        String message = switch (status) {
            case 404 -> "not found";
            case 405 -> "method not allowed";
            default -> "error";
        };
        String originalUri = String.valueOf(
                request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI));

        if (originalUri.startsWith("/api/")) {
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "status", status,
                            "error", message,
                            "endpoints", ENDPOINTS));
        }
        String body = status + " " + message + "\n" + ENDPOINTS + "\n";
        return ResponseEntity.status(status)
                .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                .body(body);
    }

    private static int status(HttpServletRequest request) {
        Integer code = (Integer) request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        return code != null ? code : 500;
    }
}
