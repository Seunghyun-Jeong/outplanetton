package com.example.sns;

import com.example.messages.lock.SchedulerLockConfig;
import com.example.messages.lock.ShedLock;
import com.example.messages.notification.NotificationDeliveryMetrics;
import com.example.messages.notification.NotificationEventJson;
import com.example.messages.push.PushPublishMetrics;
import com.example.messages.push.PushPublisher;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@EntityScan(basePackageClasses = {SnsApplication.class, ShedLock.class})
@Import({NotificationEventJson.class, NotificationDeliveryMetrics.class, PushPublisher.class, PushPublishMetrics.class,
		SchedulerLockConfig.class})
public class SnsApplication {

	public static void main(String[] args) {
		SpringApplication.run(SnsApplication.class, args);
	}

}
