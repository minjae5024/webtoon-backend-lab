package com.study.serial.search;

import java.util.Locale;

/**
 * API 없이 만드는 결정적 벡터. 공백을 뺀 글자의 한 글자·두 글자 조합을 해시해 1,024칸에 더하고 길이를 1로 맞춘다.
 * 같은 글자를 많이 공유할수록 코사인 거리가 가까워진다. 의미를 이해하지 못하므로 검색 품질 평가에는 쓰지 않는다.
 */
class HashEmbedder implements Embedder {

	@Override
	public float[] embed(String text) {
		String s = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
		float[] vector = new float[DIMENSIONS];
		for (int i = 0; i < s.length(); i++) {
			add(vector, s.substring(i, i + 1), 0.5f);
			if (i + 1 < s.length()) {
				add(vector, s.substring(i, i + 2), 1.0f);
			}
		}
		double norm = 0;
		for (float v : vector) {
			norm += v * v;
		}
		if (norm == 0) {
			vector[0] = 1;
			return vector;
		}
		float scale = (float) (1 / Math.sqrt(norm));
		for (int i = 0; i < vector.length; i++) {
			vector[i] *= scale;
		}
		return vector;
	}

	@Override
	public String model() {
		return "hash-bigram-1024";
	}

	private static void add(float[] vector, String gram, float weight) {
		int h = gram.hashCode();
		int index = Math.floorMod(h, DIMENSIONS);
		// 두 번째 해시로 부호를 정해, 서로 다른 조합이 같은 칸에 부딪혀도 평균적으로 상쇄되게 한다
		float sign = (Integer.rotateLeft(h * 0x9E3779B9, 16) & 1) == 0 ? 1 : -1;
		vector[index] += sign * weight;
	}

}
