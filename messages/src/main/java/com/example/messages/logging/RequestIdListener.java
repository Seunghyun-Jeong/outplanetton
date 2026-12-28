package com.example.messages.logging;

import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;

/**
 * 요청을 처리하는 동안 로그에 요청 ID를 붙인다.
 *
 * 필터에서 넣고 빼지 않는 이유: 처리되지 않은 예외의 스택 트레이스는 Tomcat(StandardWrapperValve)이 필터 체인이 끝난
 * 뒤에 찍는다. 필터의 finally에서 MDC를 비우면 정작 500 로그에 ID가 없다. 이 리스너는 그보다 바깥(StandardHostValve)에서
 * 불린다.
 */
public class RequestIdListener implements ServletRequestListener {

    @Override
    public void requestInitialized(ServletRequestEvent event) {
        MDC.put(RequestId.MDC_KEY, RequestId.of((HttpServletRequest) event.getServletRequest()));
    }

    @Override
    public void requestDestroyed(ServletRequestEvent event) {
        MDC.remove(RequestId.MDC_KEY);
    }
}
