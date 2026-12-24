package com.example.sns.advice;

import com.example.messages.web.ApiExceptionHandler;
import com.example.sns.exception.ImageBusyException;
import com.example.sns.exception.NotificationUnavailableException;
import com.example.sns.exception.StorageUnavailableException;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 두 앱 공통 처리(ApiExceptionHandler)에 본 앱에만 있는 예외를 더한다 */
@Slf4j
@RestControllerAdvice(annotations = RestController.class)
public class GlobalExceptionHandler extends ApiExceptionHandler {

    /** 같은 회원을 동시에 고쳐 낙관적 락에 걸린 경우. 늦은 쪽을 버려야 먼저 저장한 정지 같은 값이 덮이지 않는다 */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, String>> handleConflict(OptimisticLockingFailureException e) {
        return body(HttpStatus.CONFLICT, "다른 변경과 겹쳤습니다. 다시 시도해 주세요.");
    }

    @ExceptionHandler(NotificationUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleNotificationUnavailable(NotificationUnavailableException e) {
        log.warn("알림 앱을 부르지 못했다: {}", e.getCause().toString());
        return body(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(StorageUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleStorageUnavailable(StorageUnavailableException e) {
        log.warn("사진 저장소를 부르지 못했다: {}", e.getCause().toString());
        return body(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(ImageBusyException.class)
    public ResponseEntity<Map<String, String>> handleImageBusy(ImageBusyException e) {
        log.warn("사진 처리 차례가 오지 않아 업로드를 거절했다");
        return body(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    /** 요청 DTO의 @Size, @Pattern 같은 검증에 걸린 경우 */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<Map<String, String>> handleValidationException(BindException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .filter(m -> m != null && !m.isBlank())
                .findFirst()
                .orElse("입력값이 올바르지 않습니다.");

        return body(HttpStatus.BAD_REQUEST, message);
    }
}
