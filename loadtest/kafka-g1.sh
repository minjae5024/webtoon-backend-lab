#!/usr/bin/env bash
# 실험 G1. 브로커 한 대가 갑자기 죽을 때 acks 설정에 따라 확인(ack)받은 메시지를 잃는가. 사용자 PC에서 실행한다.
# Kafka 브로커 3대(Terraform kafka_cluster = true, deploy.sh kafka-cluster)가 떠 있어야 한다.
#
#   loadtest/kafka-g1.sh <acks: 1 | all> [메시지 수 (기본 300000)] [초당 (기본 10000)] [죽이기 전 초 (기본 10)]
#
# 1. 토픽을 새로 만든다(파티션 3, 복제 3, min.insync.replicas 2)
# 2. Kafka의 검증용 생산자(kafka-verifiable-producer)로 번호 붙은 메시지를 보낸다. 확인받은 번호가 줄마다 찍힌다
# 3. 도중에 파티션 0의 리더 브로커를 SIGKILL로 죽인다
# 4. 생산이 끝나면 죽인 브로커를 살리고, 토픽을 처음부터 끝까지 읽는다
# 5. 확인받은 번호 중 읽지 못한 것(유실), 두 번 읽은 것(중복), 확인이 끊겼던 가장 긴 시간(리더 선출)을 센다
#
# 결과는 results/<시각>-kafka-g1-acks<값>/ 에 생산자 출력, 읽은 값, 요약이 남는다.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
acks=${1:?acks: 1 또는 all}
messages=${2:-300000}
throughput=${3:-10000}
kill_after=${4:-10}
BROKERS=10.10.1.51:9092,10.10.1.52:9092,10.10.1.53:9092
IMAGE=apache/kafka:4.0.0
topic="g1-acks$acks-$(date -u +%H%M%S)"
# 검증용 생산자는 acks를 숫자로만 받는다. all은 -1이다
acks_number=$([[ $acks == all ]] && echo -1 || echo "$acks")
out=$ROOT/loadtest/results/$(date -u +%Y%m%dT%H%M%SZ)-kafka-g1-acks$acks
mkdir -p "$out"

kafka() {  # kafka <도구> [인자...]: load-1에서 Kafka 명령 도구를 돌린다
  local tool=$1; shift
  ssh load-1 "docker run --rm -i --network host $IMAGE /opt/kafka/bin/$tool $*" < /dev/null
}

# 출력이 많은 도구는 load-1의 파일에 쓰고 끝난 뒤 압축해 받는다. 생산자는 확인받은 메시지마다 한 줄(약 150바이트)을
# 찍어 초당 2만 건이면 약 3MB/s다. ssh로 바로 받으면 PC 회선(Tailscale 중계면 초당 1MB 안팎)에서 출력이 막히고,
# 출력을 찍는 생산자 콜백이 멈춰 처리량과 확인이 끊긴 시간이 브로커가 아니라 회선을 잰다
REMOTE=/tmp/serial-g1-$topic
kafka_to_file() {  # kafka_to_file <load-1의 파일 이름> <도구> [인자...]
  local file=$1 tool=$2; shift 2
  ssh load-1 "mkdir -p $REMOTE && docker run --rm --network host $IMAGE /opt/kafka/bin/$tool $* > $REMOTE/$file 2> $REMOTE/$file.err" < /dev/null
}
fetch() {  # fetch <load-1의 파일 이름> <받을 파일>
  ssh load-1 "gzip -c $REMOTE/$1" < /dev/null | gunzip > "$2"
}

leader_of_partition0() {
  # 죽은 브로커에 붙으려는 경고가 표준 오류로 나온다. 결과만 쓴다
  kafka kafka-topics.sh --bootstrap-server "$BROKERS" --describe --topic "$topic" 2> /dev/null \
    | sed -n 's/.*Partition: 0[[:space:]]*Leader: \([0-9]*\).*/\1/p' | head -1
}

say() { echo "$(date -u +%T) $*" | tee -a "$out/summary.txt"; }
# 밀리초 시각. date의 %3N은 coreutils 구현마다 다르게 다뤄(Ubuntu 26.04에서 9자리 나노초가 나왔다) 쓰지 않는다
now_ms() { python3 -c 'import time; print(int(time.time() * 1000))'; }

say "토픽 $topic, acks=$acks, 메시지 $messages개, 초당 $throughput, ${kill_after}초 뒤 파티션 0의 리더를 죽인다"
kafka kafka-topics.sh --bootstrap-server "$BROKERS" --create --topic "$topic" \
  --partitions 3 --replication-factor 3 --config min.insync.replicas=2 > /dev/null
sleep 3
leader=$(leader_of_partition0)
say "파티션 0의 리더: 브로커 $leader"

# 생산자가 끝나기를 기다리는 동안 리더를 죽여야 하므로 뒤로 돌린다
kafka_to_file producer.jsonl kafka-verifiable-producer.sh --bootstrap-server "$BROKERS" --topic "$topic" \
  --max-messages "$messages" --throughput "$throughput" --acks "$acks_number" &
producer=$!

sleep "$kill_after"
say "브로커 $leader(kafka-$leader)를 SIGKILL"
killed_at=$(now_ms)
ssh "kafka-$leader" "cd /opt/serial/kafka-cluster && docker compose kill -s SIGKILL kafka" < /dev/null > /dev/null 2>&1
# 컨트롤러는 브로커의 심장 박동이 끊긴 지 broker.session.timeout.ms(기본 9초) 뒤에 죽었다고 보고 리더를 바꾼다
for second in $(seq 1 40); do
  now_leader=$(leader_of_partition0)
  if [[ -n $now_leader && $now_leader != "$leader" ]]; then
    say "새 리더: 브로커 $now_leader (죽인 뒤 약 $(( ($(now_ms) - killed_at) / 1000 ))초에 확인)"
    break
  fi
  sleep 1
done

wait "$producer" || say "생산자가 0이 아닌 코드로 끝났다(오류 응답이 있었을 수 있다)"
fetch producer.jsonl "$out/producer.jsonl"
fetch producer.jsonl.err "$out/producer.err"
say "생산 끝. 브로커 $leader를 살린다"
ssh "kafka-$leader" "cd /opt/serial/kafka-cluster && docker compose up -d --wait kafka" < /dev/null > /dev/null 2>&1
sleep 10

say "처음부터 끝까지 읽는다"
kafka_to_file consumed.txt kafka-console-consumer.sh --bootstrap-server "$BROKERS" --topic "$topic" --from-beginning \
  --timeout-ms 20000 || true
fetch consumed.txt "$out/consumed.txt"
ssh load-1 "rm -rf $REMOTE" < /dev/null

python3 - "$out" "$killed_at" <<'PY' | tee -a "$out/summary.txt"
import collections, json, sys
out, killed_at = sys.argv[1], int(sys.argv[2])
acked, errors, success_times = set(), collections.Counter(), []
for line in open(f"{out}/producer.jsonl", encoding="utf-8"):
    try:
        e = json.loads(line)
    except json.JSONDecodeError:
        continue
    if e.get("name") == "producer_send_success":
        acked.add(e["value"])
        success_times.append(e["timestamp"])
    elif e.get("name") == "producer_send_error":
        errors[e.get("exception", "?").split(":")[0]] += 1
consumed = [l.strip() for l in open(f"{out}/consumed.txt", encoding="utf-8") if l.strip()]
counts = collections.Counter(consumed)
lost = acked - set(counts)
dup = sum(c - 1 for c in counts.values() if c > 1)
success_times.sort()
gaps = [(b - a, a) for a, b in zip(success_times, success_times[1:])]
gap, gap_at = max(gaps) if gaps else (0, killed_at)
print(f"확인받은 메시지 {len(acked):,}개, 오류 응답 {sum(errors.values()):,}개 {dict(errors)}")
print(f"읽은 메시지 {len(consumed):,}개 (서로 다른 값 {len(counts):,}개)")
print(f"유실(확인받았지만 읽지 못함) {len(lost):,}개, 중복 {dup:,}개")
print(f"확인이 끊긴 가장 긴 시간 {gap:,} ms (죽인 시각부터 {gap_at - killed_at:,} ms 뒤에 시작)")
if lost:
    print("유실 예시:", sorted(lost, key=int)[:10])
PY
say "결과: $out"
