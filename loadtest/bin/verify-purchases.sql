-- 구매 측정 뒤 정합성 점검. 모든 값이 0이어야 한다. 원본에서 실행한다.
-- 중복 구매는 유니크 제약이 막으므로 늘 0이다. 차감 방식이 틀리면(none) 잔액과 원장이 어긋난다.
SELECT 'duplicate_purchase' AS check_name, COUNT(*) AS violations FROM (
  SELECT member_id, episode_id FROM purchase GROUP BY member_id, episode_id HAVING COUNT(*) > 1) d
UNION ALL
-- 지갑 잔액 = 원장 합계
SELECT 'wallet_ledger_mismatch', COUNT(*) FROM wallet w
  LEFT JOIN (SELECT member_id, SUM(amount) total FROM wallet_ledger GROUP BY member_id) l ON l.member_id = w.member_id
  WHERE w.balance <> COALESCE(l.total, 0)
UNION ALL
SELECT 'negative_balance', COUNT(*) FROM wallet WHERE balance < 0
UNION ALL
-- 구매마다 원장 차감이 하나씩
SELECT 'purchase_without_ledger', COUNT(*) FROM purchase p
  WHERE NOT EXISTS (SELECT 1 FROM wallet_ledger l WHERE l.reason = 'PURCHASE' AND l.purchase_id = p.id);
