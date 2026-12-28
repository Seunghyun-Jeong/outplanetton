package com.example.notification;

import com.example.messages.json.EventJson;
import com.example.messages.lock.SchedulerLockConfig;
import com.example.messages.lock.ShedLock;
import com.example.messages.logging.RequestIdFilter;
import com.example.messages.logging.RequestIdListener;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.push.PushPublishMetrics;
import com.example.messages.push.PushPublisher;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling   // 소비 기록 정리
@EntityScan(basePackageClasses = {NotificationApplication.class, ShedLock.class})
@Import({EventJson.class, NotificationDeliveryMetrics.class, PushPublisher.class, PushPublishMetrics.class,
        SchedulerLockConfig.class, RequestIdFilter.class, RequestIdListener.class})
public class NotificationApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationApplication.class, args);
    }
}
