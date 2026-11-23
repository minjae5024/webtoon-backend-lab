package com.study.serial;

import org.springframework.boot.SpringApplication;

public class TestSerialPlatformApplication {

	public static void main(String[] args) {
		SpringApplication.from(SerialPlatformApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
