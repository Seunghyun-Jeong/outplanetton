package com.example.messages.logging;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.slf4j.MDC;

/**
 * 요청 ID. 앞단(nginx)이 만들어 HTTP와 Kafka 헤더로 넘기고, 로그에서 ID 하나로 앱들의 기록을 찾는 데 쓴다.
 * 이름, 형식, 생성, MDC에 넣고 빼는 것을 세 앱이 같이 쓴다.
 */
public final class RequestId {

    /** HTTP와 Kafka 메시지의 헤더 이름 */
    public static final String HEADER = "X-Request-Id";

    /** ECS 표준 필드 이름 */
    public static final String MDC_KEY = "http.request.id";

    /** nginx의 $request_id 형식. 로그에 임의의 문자열이 들어오지 않게 이 형식만 이어받는다 */
    private static final Pattern FORMAT = Pattern.compile("[0-9a-f]{32}");

    private static final String ATTRIBUTE = RequestId.class.getName();

    private RequestId() {
    }

    /** 이 HTTP 요청의 ID. 처음 부를 때 헤더에서 이어받거나 새로 만들고, 그 뒤로는 같은 값을 준다 */
    static String of(HttpServletRequest request) {
        String id = (String) request.getAttribute(ATTRIBUTE);
        if (id == null) {
            String header = request.getHeader(HEADER);
            id = header != null && FORMAT.matcher(header).matches()
                    ? header
                    : UUID.randomUUID().toString().replace("-", "");
            request.setAttribute(ATTRIBUTE, id);
        }
        return id;
    }

    /** 지금 스레드가 처리 중인 요청의 ID. 요청 밖이면 null */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** try 블록 동안 로그에 ID를 붙인다. ID가 없으면 아무것도 하지 않는다(try-with-resources는 null을 받는다) */
    public static MDC.MDCCloseable putMdc(String id) {
        return id == null ? null : MDC.putCloseable(MDC_KEY, id);
    }

    /** Kafka 메시지의 ID. 헤더가 없으면 null */
    public static String read(Headers headers) {
        Header header = headers.lastHeader(HEADER);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    public static void write(Headers headers, String id) {
        if (id != null) {
            headers.add(HEADER, id.getBytes(StandardCharsets.UTF_8));
        }
    }
}
