-- 첫 초기화의 마지막에 한 번 실행된다. PERSIST_ONLY는 지금 값은 그대로 두고 mysqld-auto.cnf에만 남기므로
-- 초기화가 끝나고 서버가 다시 뜰 때부터 복제 스레드 말고는 아무도 쓰지 못한다. 앱이 실수로 복제본에 써도 오류가 난다.
SET PERSIST_ONLY read_only = ON;
SET PERSIST_ONLY super_read_only = ON;
