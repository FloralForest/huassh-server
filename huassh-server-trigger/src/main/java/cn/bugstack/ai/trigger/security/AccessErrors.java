package cn.bugstack.ai.trigger.security;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestControllerAdvice
public class AccessErrors {
    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, String>> denied() {
        return ResponseEntity.status(403).body(Map.of("code", "403", "info", "资源不存在或无权访问"));
    }
}
