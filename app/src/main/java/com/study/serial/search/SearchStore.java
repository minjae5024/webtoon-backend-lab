package com.study.serial.search;

import java.util.List;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;

/** 검색 색인 표(series_embedding) 접근. 벡터는 '[0.1,0.2,...]' 문자열로 넘기고 SQL에서 vector로 바꾼다. */
public class SearchStore {

	public record Indexed(long seriesId, String title, String genre) {
	}

	private final JdbcClient jdbc;

	SearchStore(DataSource dataSource) {
		this.jdbc = JdbcClient.create(dataSource);
	}

	void upsert(long seriesId, String title, String genre, String searchText, float[] embedding, String model) {
		this.jdbc.sql("""
				INSERT INTO series_embedding (series_id, title, genre, search_text, embedding, model, updated_at)
				VALUES (?, ?, ?, ?, ?::vector, ?, now())
				ON CONFLICT (series_id) DO UPDATE SET title = EXCLUDED.title, genre = EXCLUDED.genre,
				    search_text = EXCLUDED.search_text, embedding = EXCLUDED.embedding, model = EXCLUDED.model,
				    updated_at = now()
				""").params(seriesId, title, genre, searchText, literal(embedding), model).update();
	}

	List<Long> indexedIds(String model) {
		return this.jdbc.sql("SELECT series_id FROM series_embedding WHERE model = ?").param(model).query(Long.class).list();
	}

	/** 코사인 거리(<=>) 순. 벡터 인덱스가 없으면 전수 비교한다. */
	List<Long> nearest(float[] query, int limit) {
		return this.jdbc.sql("SELECT series_id FROM series_embedding ORDER BY embedding <=> ?::vector LIMIT ?")
			.params(literal(query), limit)
			.query(Long.class)
			.list();
	}

	/** 검색어를 포함하는 작품을 트라이그램 유사도 순으로. */
	List<Long> keyword(String query, int limit) {
		return this.jdbc.sql("""
				SELECT series_id FROM series_embedding WHERE search_text ILIKE ?
				ORDER BY similarity(search_text, ?) DESC, series_id LIMIT ?
				""").params("%" + escapeLike(query) + "%", query, limit).query(Long.class).list();
	}

	List<Indexed> find(List<Long> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return this.jdbc.sql("SELECT series_id, title, genre FROM series_embedding WHERE series_id IN (:ids)")
			.param("ids", ids)
			.query((rs, i) -> new Indexed(rs.getLong("series_id"), rs.getString("title"), rs.getString("genre")))
			.list();
	}

	public void clear() {
		this.jdbc.sql("TRUNCATE TABLE series_embedding").update();
	}

	static String literal(float[] vector) {
		StringBuilder sb = new StringBuilder(vector.length * 10).append('[');
		for (int i = 0; i < vector.length; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(vector[i]);
		}
		return sb.append(']').toString();
	}

	private static String escapeLike(String value) {
		return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

}
