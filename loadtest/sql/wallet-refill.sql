-- 지갑 잔액을 처음 충전액으로 되돌린다. 원본(db-1)에서 실행한다. 실행기가 쉴 때 한다.
--   loadtest/sql.sh db-1 --root wallet-refill.sql             10만 명씩 나눠 전부
--   loadtest/sql.sh db-1 --root wallet-refill.sql batch=50000
-- 본 가동의 구매 실험과 mixed 부하가 지갑을 비웠다(11/28 13:37 잔액 3,000 이상 0명, 0원 371,021명). 그대로 두면 구매가
-- 차감까지 가지 않고 잔액 부족(402)으로 끝나, 구매 방식의 비교(A3)와 구매가 섞인 부하가 처음 측정과 다른 조건이 된다.
--
-- 회원마다 처음 충전액(데이터 생성기가 넣은 첫 CHARGE 원장)과 지금 잔액의 차이를 CHARGE 원장으로 남기고 잔액을 그만큼 올린다.
-- 그래서 잔액 = 원장 합계가 맞던 회원은 그대로 맞고, 어긋난 회원(none 방식의 결과)은 어긋난 만큼 그대로 남는다(verify-purchases의
-- 불일치 수가 바뀌지 않는다). 다시 실행하면 바꾸는 것이 없다(처음 충전액보다 잔액이 적은 지갑만 고친다).
-- 범위마다 지갑을 먼저 잠그고 한 트랜잭션으로 원장과 잔액을 함께 고친다. 프로시저는 끝나면 지운다.

SET @batch = IFNULL(@batch, 100000);
SET @started = UTC_TIMESTAMP(6);
SELECT COUNT(*) AS wallets, SUM(balance >= 3000) AS rich_before, SUM(balance = 0) AS empty_before FROM wallet;

DROP PROCEDURE IF EXISTS exp_wallet_refill;
DELIMITER //
CREATE PROCEDURE exp_wallet_refill(IN batch_size BIGINT)
BEGIN
  DECLARE lo BIGINT DEFAULT 0;
  DECLARE top BIGINT;
  DECLARE locked BIGINT;
  SELECT MAX(member_id) INTO top FROM wallet;
  WHILE lo < top DO
    START TRANSACTION;
    SELECT COUNT(*) INTO locked FROM wallet WHERE member_id > lo AND member_id <= lo + batch_size FOR UPDATE;
    INSERT INTO wallet_ledger (member_id, amount, reason, created_at)
      SELECT w.member_id, f.amount - w.balance, 'CHARGE', UTC_TIMESTAMP(6)
      FROM wallet w
      JOIN (SELECT l.member_id, l.amount FROM wallet_ledger l
            JOIN (SELECT member_id, MIN(id) AS id FROM wallet_ledger
                  WHERE reason = 'CHARGE' AND member_id > lo AND member_id <= lo + batch_size GROUP BY member_id) m
              ON m.id = l.id) f ON f.member_id = w.member_id
      WHERE w.member_id > lo AND w.member_id <= lo + batch_size AND w.balance < f.amount;
    UPDATE wallet w
      JOIN (SELECT l.member_id, l.amount FROM wallet_ledger l
            JOIN (SELECT member_id, MIN(id) AS id FROM wallet_ledger
                  WHERE reason = 'CHARGE' AND member_id > lo AND member_id <= lo + batch_size GROUP BY member_id) m
              ON m.id = l.id) f ON f.member_id = w.member_id
      SET w.balance = f.amount
      WHERE w.member_id > lo AND w.member_id <= lo + batch_size AND w.balance < f.amount;
    COMMIT;
    SET lo = lo + batch_size;
  END WHILE;
END //
DELIMITER ;

CALL exp_wallet_refill(@batch);
DROP PROCEDURE exp_wallet_refill;

SELECT COUNT(*) AS charged, COALESCE(SUM(amount), 0) AS charged_amount FROM wallet_ledger
  WHERE reason = 'CHARGE' AND created_at >= @started;
SELECT COUNT(*) AS wallets, SUM(balance >= 3000) AS rich_after, SUM(balance = 0) AS empty_after FROM wallet;
