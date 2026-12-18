# 거래 보관 (archiver)

Kafka `chainwatch.raw-transactions` 토픽을 읽어 Parquet 파일로 보관합니다. 별도 컨슈머 그룹(`chainwatch-archiver`)을 쓰므로 수집·탐지에는 영향을 주지 않습니다.

## 저장 형식

```
/data/transactions/dt=2026-12-16/part-0-000000003318470.parquet
/data/transactions/_rejected/part-1-000000000040000.jsonl
```

- `dt`는 Kafka에 발행된 날짜(UTC)입니다. 파티션마다 5만 건 또는 1시간 단위로 파일 하나를 만듭니다.
- 파일 이름은 파티션과 첫 오프셋입니다. 저장한 뒤에만 오프셋을 커밋하므로, 중간에 종료되어도 같은 파일을 다시 써서 빠지거나 겹치지 않습니다.
- `inputData`는 앞 100바이트(`input_head`)와 원래 길이(`input_size`)만 남깁니다. 나머지 필드는 모두 보관합니다.
- 읽을 수 없는 메시지는 원문을 `_rejected`에 남기고 넘어갑니다.
- 체인 재구성(reorg)으로 같은 거래가 두 번 발행될 수 있습니다. 집계할 때는 `tx_hash`로 중복을 제거합니다.

2026-12-17에 실제 거래 6만 건으로 잰 크기는 건당 97바이트입니다(원본 JSON의 약 5%). 하루 170만 건이면 약 0.17GB, 1년에 약 60GB입니다.

## 홈서버에 추가

`/opt/home-server/chainwatch-deploy/compose.yml`의 `services`와 `volumes`에 추가합니다. 이후에는 CD가 이미지를 교체합니다.

```yaml
  archiver:
    image: ghcr.io/bitofsyn/chainwatch-archiver:<커밋 SHA 40자>
    container_name: chainwatch-archiver
    restart: unless-stopped
    environment:
      ARCHIVER_BOOTSTRAP_SERVERS: chainwatch-kafka:9092
    volumes:
      - archive-data:/data
    mem_limit: 512m
    cpus: 0.5
    security_opt:
      - no-new-privileges:true

volumes:
  archive-data:
```

처음 시작하면 토픽에 남아 있는 거래부터 모두 저장합니다. 토픽 보관 기간(24시간)보다 오래 멈춰 있으면 그사이 거래는 보관되지 않고, 로그에 빠진 오프셋 구간을 남깁니다.

| 변수 | 기본값 | 설명 |
|---|---|---|
| `ARCHIVER_BOOTSTRAP_SERVERS` | `kafka:9092` | Kafka 주소 |
| `ARCHIVER_TOPIC` | `chainwatch.raw-transactions` | 읽을 토픽 |
| `ARCHIVER_GROUP_ID` | `chainwatch-archiver` | 오프셋을 저장할 그룹 |
| `ARCHIVER_OUTPUT_DIR` | `/data/transactions` | 저장 위치 |
| `ARCHIVER_FLUSH_ROWS` | `50000` | 파일 하나에 담는 최대 건수(파티션별) |
| `ARCHIVER_FLUSH_SECONDS` | `3600` | 파일을 만드는 최대 간격(초) |
| `ARCHIVER_MIN_FREE_GB` | `20` | 디스크 여유가 이보다 작으면 저장을 멈추고 기다림 |

오래된 파일을 자동으로 지우지는 않습니다. 지우려면 `dt=` 디렉터리를 통째로 삭제합니다.

## 조회

DuckDB로 파일을 바로 조회합니다.

```sql
select dt, count(distinct tx_hash) as transactions, sum(value_eth) as eth
from read_parquet('/data/transactions/dt=*/*.parquet', hive_partitioning = true)
group by dt order by dt;
```

## 테스트

```bash
python -m pip install -r requirements-dev.txt
ruff check .          # 린트(형식은 바꾸지 않는다)
pytest -q
pytest --cov=app -q   # 커버리지 확인
```

### 의존성 잠금

직접 의존성은 `requirements.in`(개발용은 `requirements-dev.in`)에만 적는다. `requirements.txt`와
`requirements-dev.txt`는 pip-compile이 만든 잠금 파일(전이 의존성 포함, 해시 고정)이라 직접 고치지 않는다.
`.in`을 바꿨거나 버전을 올릴 때는 Python 3.12에서 아래 명령으로 다시 만든다(`pip install pip-tools` 필요,
전체 버전을 올리려면 두 명령에 `--upgrade` 추가).

```bash
pip-compile --generate-hashes --allow-unsafe --strip-extras requirements.in && pip-compile --generate-hashes --allow-unsafe --strip-extras requirements-dev.in
```
