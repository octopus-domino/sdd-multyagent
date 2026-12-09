package org.sdd.common;

import org.springframework.http.HttpStatus;

/** Безопасная ошибка API: сообщение не содержит исходного запроса или исключения зависимости. */
public final class ApiError extends RuntimeException {
    /** Статус HTTP для вызывающей стороны. */
    private final HttpStatus status;
    /** Устойчивый машинный код причины. */
    private final String code;

    /** Создаёт ошибку с разрешённым кодом, без внутренних диагностических данных. */
    public ApiError(HttpStatus status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }

    /** Возвращает HTTP-статус. */
    public HttpStatus status() { return status; }
    /** Возвращает код причины. */
    public String code() { return code; }
    /** Ошибка синтаксиса или семантики входных данных. */
    public static ApiError invalid(String code) { return new ApiError(HttpStatus.BAD_REQUEST, code); }
    /** Ошибка недоступности внутреннего ресурса. */
    public static ApiError unavailable(String code) { return new ApiError(HttpStatus.SERVICE_UNAVAILABLE, code); }
}
