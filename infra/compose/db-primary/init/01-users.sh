#!/bin/bash
# 처음 초기화할 때 한 번 실행된다. 이 문장들은 바이너리 로그에 남아 복제본에도 그대로 만들어진다.
# (복제본은 이 계정들을 스스로 만들지 않는다. 미리 있으면 복제가 CREATE USER에서 멈춘다.)
set -euo pipefail
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER 'repl'@'10.10.%' IDENTIFIED BY '${DB_REPL_PASSWORD}';
GRANT REPLICATION SLAVE ON *.* TO 'repl'@'10.10.%';
CREATE USER 'exporter'@'%' IDENTIFIED BY '${DB_EXPORTER_PASSWORD}' WITH MAX_USER_CONNECTIONS 3;
GRANT PROCESS, REPLICATION CLIENT, SELECT ON *.* TO 'exporter'@'%';
SQL
