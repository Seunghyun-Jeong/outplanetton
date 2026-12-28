package com.example.sns.client;

import com.example.messages.logging.RequestId;
import com.example.messages.notification.NotificationApiPaths;
import com.example.messages.notification.NotificationItem;
import com.example.messages.notification.UnreadCountResponse;
import com.example.sns.exception.NotificationUnavailableException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 알림 앱을 부르는 곳. 닿지 못하거나 늦거나 오류 응답이면 NotificationUnavailableException 하나로 알린다.
 *
 * 알림 앱이 느려질 때 본 앱의 요청 스레드가 오래 붙잡히지 않게 타임아웃을 짧게 두고, 재시도하지 않는다
 * (느린 쪽에 요청을 더 얹게 된다). DB 커넥션을 쥔 채 기다리지 않도록 트랜잭션 안에서 부르지 않는다.
 */
@Component
public class NotificationClient {

    private final RestClient restClient;

    public NotificationClient(RestClient.Builder builder,
                              @Value("${notification.client.base-url}") String baseUrl,
                              @Value("${notification.client.connect-timeout}") Duration connectTimeout,
                              @Value("${notification.client.read-timeout}") Duration readTimeout) {
        // 기본값(HTTP/2)이면 평문 요청마다 HTTP/2 업그레이드 헤더가 붙는다
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .build());
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = builder.baseUrl(baseUrl).requestFactory(requestFactory)
                // 배지 스레드처럼 요청 밖에서 부르면 ID가 없다. 헤더를 붙이지 않고 알림 앱이 새로 만들게 둔다
                .requestInitializer(request -> {
                    String requestId = RequestId.current();
                    if (requestId != null) {
                        request.getHeaders().set(RequestId.HEADER, requestId);
                    }
                })
                .build();
    }

    /** 최근 알림. 최신순 */
    public List<NotificationItem> recent(Long userId) {
        return call(() -> restClient.get().uri(NotificationApiPaths.LIST, userId).retrieve()
                .body(new ParameterizedTypeReference<List<NotificationItem>>() {
                }));
    }

    public long unreadCount(Long userId) {
        return call(() -> restClient.get().uri(NotificationApiPaths.UNREAD_COUNT, userId).retrieve()
                .body(UnreadCountResponse.class)).count();
    }

    public void markAllAsRead(Long userId) {
        call(() -> restClient.post().uri(NotificationApiPaths.READ, userId).retrieve().toBodilessEntity());
    }

    private <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException | CancellationException e) {
            // 응답 타임아웃이면 Spring(6.2.6)이 요청을 취소하는데, 그 취소 예외를 RestClientException으로 바꾸지 못하고
            // 그대로 던질 때가 있다. 동시 요청 20개로 재니 800번 중 367번이었다
            throw new NotificationUnavailableException(e);
        }
    }
}
