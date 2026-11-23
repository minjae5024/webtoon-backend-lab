package com.study.serial.common.time;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * DB에는 UTC로 저장하고, "오늘" 같은 날짜 경계만 서비스 지역 시간(KST)으로 계산한다.
 * 시각은 모두 이 Clock에서 얻는다. 테스트는 시각을 바꿔 가며 공개 여부를 확인한다.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

	public static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

}
