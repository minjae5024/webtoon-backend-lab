package com.study.serial.search;

/** 문장을 1,024차원 벡터로 바꾼다. */
public interface Embedder {

	int DIMENSIONS = 1024;

	float[] embed(String text);

	String model();

}
