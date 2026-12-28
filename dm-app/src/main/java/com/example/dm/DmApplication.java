package com.example.dm;

import com.example.messages.json.EventJson;
import com.example.messages.kafka.ProducerFailureLogging;
import com.example.messages.logging.RequestIdFilter;
import com.example.messages.logging.RequestIdListener;
import com.example.messages.push.PushPublishMetrics;
import com.example.messages.push.PushPublisher;
import com.example.messages.web.ApiExceptionHandler;
import com.example.messages.web.PhotoUrls;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import({EventJson.class, PushPublisher.class, PushPublishMetrics.class, ApiExceptionHandler.class, PhotoUrls.class,
        RequestIdFilter.class, RequestIdListener.class, ProducerFailureLogging.class})
public class DmApplication {

    public static void main(String[] args) {
        SpringApplication.run(DmApplication.class, args);
    }
}
