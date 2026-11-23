package com.study.serial.common.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 하나의 애플리케이션을 api와 worker 두 역할로 나눠 띄운다. (docs/design.md 3.1)
 * app.worker.enabled=false인 인스턴스는 HTTP 요청만 받고 스케줄 작업과 메시지 소비를 하지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = WorkerConfig.ENABLED, matchIfMissing = true)
public class WorkerConfig {

	public static final String ENABLED = "app.worker.enabled";

}
