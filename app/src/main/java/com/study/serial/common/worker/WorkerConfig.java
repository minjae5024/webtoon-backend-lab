package com.study.serial.common.worker;

/**
 * 하나의 애플리케이션을 api와 worker 두 역할로 나눠 띄운다. (docs/design.md 3.1)
 * app.worker.enabled=false인 인스턴스는 HTTP 요청만 받고, worker 전용 스케줄 작업과 메시지 소비를 하지 않는다.
 * 인스턴스마다 해야 하는 작업(메모리에 모은 조회수 반영)은 이 설정과 관계없이 돈다.
 */
public final class WorkerConfig {

	public static final String ENABLED = "app.worker.enabled";

	private WorkerConfig() {
	}

}
