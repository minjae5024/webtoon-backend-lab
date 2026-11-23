-- 적재한 데이터의 무결성을 점검한다. 모든 행의 두 번째 칸이 0이어야 한다.
-- 외래 키 제약을 두지 않으므로(ADR 0003) 참조 무결성은 여기서 확인한다.

SELECT 'episode_without_series', COUNT(*) FROM episode e LEFT JOIN series s ON s.id = e.series_id WHERE s.id IS NULL;
SELECT 'subscription_without_series', COUNT(*) FROM subscription x LEFT JOIN series s ON s.id = x.series_id WHERE s.id IS NULL;
SELECT 'subscription_without_member', COUNT(*) FROM subscription x LEFT JOIN member m ON m.id = x.member_id WHERE m.id IS NULL;
SELECT 'member_without_wallet', COUNT(*) FROM member m LEFT JOIN wallet w ON w.member_id = m.id WHERE w.member_id IS NULL;
SELECT 'wallet_without_member', COUNT(*) FROM wallet w LEFT JOIN member m ON m.id = w.member_id WHERE m.id IS NULL;
SELECT 'ledger_without_member', COUNT(*) FROM wallet_ledger l LEFT JOIN member m ON m.id = l.member_id WHERE m.id IS NULL;
SELECT 'episode_without_stat', COUNT(*) FROM episode e LEFT JOIN episode_stat t ON t.episode_id = e.id WHERE t.episode_id IS NULL;
SELECT 'stat_without_episode', COUNT(*) FROM episode_stat t LEFT JOIN episode e ON e.id = t.episode_id WHERE e.id IS NULL;
SELECT 'like_without_episode', COUNT(*) FROM episode_like l LEFT JOIN episode e ON e.id = l.episode_id WHERE e.id IS NULL;
SELECT 'like_without_member', COUNT(*) FROM episode_like l LEFT JOIN member m ON m.id = l.member_id WHERE m.id IS NULL;
SELECT 'comment_without_episode', COUNT(*) FROM episode_comment c LEFT JOIN episode e ON e.id = c.episode_id WHERE e.id IS NULL;
SELECT 'comment_without_member', COUNT(*) FROM episode_comment c LEFT JOIN member m ON m.id = c.member_id WHERE m.id IS NULL;

-- 거래 내역 합계와 잔액이 같아야 구매 동시성 측정에서 정확성을 판정할 수 있다
SELECT 'wallet_balance_mismatch', COUNT(*) FROM wallet w
  LEFT JOIN (SELECT member_id, SUM(amount) AS total FROM wallet_ledger GROUP BY member_id) l ON l.member_id = w.member_id
  WHERE w.balance <> COALESCE(l.total, 0);

-- 좋아요 수 대조 보정 배치가 기준으로 삼는 관계
SELECT 'like_count_mismatch', COUNT(*) FROM episode_stat t
  LEFT JOIN (SELECT episode_id, COUNT(*) AS n FROM episode_like GROUP BY episode_id) l ON l.episode_id = t.episode_id
  WHERE t.like_count <> COALESCE(l.n, 0);

-- 회차 번호는 작품마다 1부터 빈틈없이 이어진다
SELECT 'episode_number_gap', COUNT(*) FROM (
  SELECT series_id FROM episode GROUP BY series_id HAVING MIN(episode_no) <> 1 OR MAX(episode_no) <> COUNT(*)
) g;

-- 공개 시각은 정각이다 (docs/design.md 3.4)
SELECT 'publish_not_on_the_hour', COUNT(*) FROM episode WHERE MINUTE(publish_at) <> 0 OR SECOND(publish_at) <> 0;

-- SCHEDULED 회차는 PUBLISHED 회차보다 늦게 공개된다
SELECT 'status_order_violation', COUNT(*) FROM episode s JOIN episode p ON p.series_id = s.series_id
  WHERE s.status = 'SCHEDULED' AND p.status = 'PUBLISHED' AND s.publish_at <= p.publish_at;
