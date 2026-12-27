package com.example.sns.support;

import java.io.UncheckedIOException;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 동시 요청 테스트용. 요청을 한꺼번에 출발시켜 응답별 개수를 센다 */
public final class ConcurrentRequests {

    private ConcurrentRequests() {
    }

    /** 응답을 상태 코드와 본문으로 구분한다 */
    public static Map<String, Long> send(MockMvc mockMvc, int count,
                                         IntFunction<MockHttpServletRequestBuilder> request) throws Exception {
        return send(mockMvc, count, request,
                response -> response.getStatus() + " " + body(response));
    }

    /** describe가 같은 값을 돌려주는 응답끼리 센다. 로그인 쿠키는 request가 요청마다 붙인다 */
    public static Map<String, Long> send(MockMvc mockMvc, int count,
                                         IntFunction<MockHttpServletRequestBuilder> request,
                                         Function<MockHttpServletResponse, String> describe) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(count);
        try {
            CyclicBarrier start = new CyclicBarrier(count);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                MockHttpServletRequestBuilder builder = request.apply(i);
                futures.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        return describe.apply(mockMvc.perform(builder).andReturn().getResponse());
                    } catch (Exception e) {
                        // 처리하지 않은 예외는 실제 서버라면 500이다. 원인을 실패 메시지에 남긴다
                        return "예외 " + e.getCause();
                    }
                }));
            }
            List<String> responses = new ArrayList<>();
            for (Future<String> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            return responses.stream()
                    .collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()));
        } finally {
            executor.shutdownNow();
        }
    }

    public static String body(MockHttpServletResponse response) {
        try {
            return response.getContentAsString();
        } catch (UnsupportedEncodingException e) {
            throw new UncheckedIOException(e);
        }
    }
}
