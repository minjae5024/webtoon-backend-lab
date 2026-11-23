package com.study.serial.search;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MySQL의 작품을 읽어 임베딩을 만들고 검색 색인에 넣는다.
 * CLOVA로 색인할 때는 호출 한도를 지키려고 호출 사이에 간격을 둔다. 작품 1,000개는 약 18분 걸린다.
 */
@Component
@ConditionalOnBooleanProperty(name = "app.search.enabled")
public class SeriesIndexer {

	public record Status(boolean running, int indexed, int total, String lastError, Instant startedAt,
			Instant finishedAt) {

		static Status idle() {
			return new Status(false, 0, 0, null, null, null);
		}

	}

	record Source(long id, String title, String genre, String synopsis) {

		String searchText() {
			return this.title + ". " + this.synopsis + " " + this.genre;
		}

	}

	private static final Logger log = LoggerFactory.getLogger(SeriesIndexer.class);

	private final JdbcClient jdbc;

	private final TransactionTemplate readOnly;

	private final SearchStore store;

	private final Embedder embedder;

	private final SearchSettings settings;

	private final AtomicReference<Status> status = new AtomicReference<>(Status.idle());

	SeriesIndexer(JdbcClient jdbc, PlatformTransactionManager transactionManager, SearchStore store,
			Embedder embedder, SearchSettings settings) {
		this.jdbc = jdbc;
		this.readOnly = new TransactionTemplate(transactionManager);
		this.readOnly.setReadOnly(true);
		this.store = store;
		this.embedder = embedder;
		this.settings = settings;
	}

	/** 색인한 작품 수를 돌려준다. onlyMissing이면 지금 모델로 아직 색인하지 않은 작품만 한다. */
	public int reindex(boolean onlyMissing) {
		List<Source> series = this.readOnly.execute(s -> this.jdbc
			.sql("SELECT id, title, genre, synopsis FROM series ORDER BY id")
			.query((rs, i) -> new Source(rs.getLong("id"), rs.getString("title"), rs.getString("genre"),
					rs.getString("synopsis")))
			.list());
		Set<Long> done = onlyMissing ? new HashSet<>(this.store.indexedIds(this.embedder.model())) : Set.of();
		List<Source> todo = series.stream().filter(s -> !done.contains(s.id())).toList();
		Instant started = Instant.now();
		this.status.set(new Status(true, 0, todo.size(), null, started, null));

		int indexed = 0;
		Duration interval = this.embedder instanceof ClovaEmbedder ? this.settings.getIndexCallInterval() : Duration.ZERO;
		try {
			for (Source s : todo) {
				this.store.upsert(s.id(), s.title(), s.genre(), s.searchText(), this.embedder.embed(s.searchText()),
						this.embedder.model());
				indexed++;
				this.status.set(new Status(true, indexed, todo.size(), null, started, null));
				if (!interval.isZero()) {
					Thread.sleep(interval);
				}
			}
			this.status.set(new Status(false, indexed, todo.size(), null, started, Instant.now()));
		}
		catch (Exception e) {
			log.warn("series reindex stopped after {}: {}", indexed, e.getMessage());
			this.status.set(new Status(false, indexed, todo.size(), e.getMessage(), started, Instant.now()));
			if (e instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
		}
		return indexed;
	}

	/** 다른 색인이 돌고 있으면 시작하지 않는다. */
	public boolean startAsync(boolean onlyMissing) {
		Status current = this.status.get();
		if (current.running()) {
			return false;
		}
		Thread.ofVirtual().name("series-reindex").start(() -> reindex(onlyMissing));
		return true;
	}

	public Status status() {
		return this.status.get();
	}

}
