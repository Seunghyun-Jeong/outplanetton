package com.example.sns;

import com.example.messages.json.EventJson;
import com.example.messages.kafka.ProducerFailureLogging;
import com.example.messages.lock.SchedulerLockConfig;
import com.example.messages.lock.ShedLock;
import com.example.messages.logging.RequestIdFilter;
import com.example.messages.logging.RequestIdListener;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.push.PushPublishMetrics;
import com.example.messages.push.PushPublisher;
import com.example.messages.web.PhotoUrls;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Import;

// UserDetailsService 빈이 없으면 Spring Boot가 기본 사용자를 만들고 임의 비밀번호를 로그에 남긴다
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EntityScan(basePackageClasses = {SnsApplication.class, ShedLock.class})
@Import({EventJson.class, NotificationDeliveryMetrics.class, SchedulerLockConfig.class, PhotoUrls.class,
		RequestIdFilter.class, RequestIdListener.class, ProducerFailureLogging.class,
		PushPublisher.class, PushPublishMetrics.class})
public class SnsApplication {

	public static void main(String[] args) {
		SpringApplication.run(SnsApplication.class, args);
	}

}
