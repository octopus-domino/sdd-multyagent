package org.sdd.common;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Не передаёт вызывающей стороне сообщения драйверов, SQL, содержимое документов и секреты. */
@RestControllerAdvice
public class ApiErrors {
    /** Обрабатывает предусмотренную контрактом ошибку. */
    @ExceptionHandler(ApiError.class)
    public ResponseEntity<Map<String,String>> api(ApiError error) {
        return ResponseEntity.status(error.status()).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(Map.of("code", error.code()));
    }

    /** Ошибка формата параметра URL. */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String,String>> parameter(Exception error) {
        return ResponseEntity.badRequest().contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(Map.of("code", "invalid-parameter"));
    }

    /** Неизвестная ошибка требует диагностики в разрешённой среде, без выдачи её текста. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,String>> unexpected(Exception error) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(Map.of("code", "internal-error"));
    }
}
