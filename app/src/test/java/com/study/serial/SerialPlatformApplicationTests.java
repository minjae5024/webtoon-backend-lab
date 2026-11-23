package com.study.serial;

import com.study.serial.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SerialPlatformApplicationTests extends IntegrationTest {

	@Test
	@DisplayName("상태 확인과 Prometheus 지표가 열려 있고, 원본 커넥션 풀 지표가 나온다")
	void exposesHealthAndConnectionPoolMetrics() {
		assertThat(this.mvc.get().uri("/actuator/health")).hasStatusOk().bodyJson().extractingPath("$.status")
			.isEqualTo("UP");
		assertThat(this.mvc.get().uri("/actuator/prometheus")).hasStatusOk()
			.bodyText()
			.contains("hikaricp_connections_pending{pool=\"primary\"");
	}

}
