import json
from datetime import datetime, timezone
from decimal import Decimal

import duckdb
import pyarrow.parquet as pq
import pytest

from app.archive import Archive

DAY1 = int(datetime(2026, 12, 16, 23, 59, tzinfo=timezone.utc).timestamp() * 1000)
DAY2 = DAY1 + 120_000


def message(n: int, **overrides) -> bytes:
    """백엔드가 실제로 보내는 형식: 시각은 소수점 있는 epoch 초, 금액은 JSON 숫자."""
    event = {
        "txHash": f"0x{n:064x}", "blockNumber": 26646273, "fromAddress": "0xaa", "toAddress": "0xbb",
        "valueEth": 0, "gas": 51140, "gasPriceWei": 3000000000, "maxFeePerGasWei": None,
        "maxPriorityFeePerGasWei": None, "nonce": 31, "inputData": "0x", "transactionType": "LEGACY",
        "contractAddress": None, "timestamp": 1797464903.0, "network": "ethereum-mainnet",
        "collectedAt": 1797464912.5,
    }
    return json.dumps(event | overrides).encode()


class Harness:
    def __init__(self, path, flush_rows=1000, flush_seconds=3600):
        self.path, self.now, self.commits = path, 0.0, []
        self.archive = Archive(path, lambda p, o: self.commits.append((p, o)),
                               flush_rows, flush_seconds, clock=lambda: self.now)

    def files(self):
        return sorted(str(p.relative_to(self.path)) for p in self.path.rglob("*") if p.is_file())

    def offsets(self):
        glob = str(self.path / "dt=*" / "*.parquet")
        return [r[0] for r in duckdb.sql(
            f"select kafka_offset from read_parquet('{glob}') order by 1").fetchall()]


def test_preserves_values_exactly(tmp_path):
    h = Harness(tmp_path, flush_rows=1)
    raw = message(1).decode().replace('"valueEth": 0', '"valueEth": 1234567.123456789012345678') \
        .replace('"timestamp": 1797464903.0', '"timestamp": 1797464903.123456789')
    big_fee = 10**21  # int64 를 넘는 수수료 상한
    raw = raw.replace('"maxFeePerGasWei": null', f'"maxFeePerGasWei": {big_fee}')
    h.archive.add(0, 7, DAY1, raw.encode())

    row = pq.read_table(tmp_path / "dt=2026-12-16" / "part-0-000000000000007.parquet").to_pylist()[0]
    assert row["value_eth"] == Decimal("1234567.123456789012345678")
    assert row["max_fee_per_gas_wei"] == big_fee
    assert row["block_time"] == datetime.fromtimestamp(1797464903, timezone.utc).replace(microsecond=123456)
    assert (row["kafka_partition"], row["kafka_offset"]) == (0, 7)


def test_truncates_input_but_keeps_its_size(tmp_path):
    h = Harness(tmp_path, flush_rows=1)
    h.archive.add(0, 0, DAY1, message(1, inputData="0x" + "ab" * 5000, toAddress=None, valueEth=1e-18))
    row = pq.read_table(next(tmp_path.rglob("*.parquet"))).to_pylist()[0]
    assert row["input_head"] == "0x" + "ab" * 100
    assert row["input_size"] == 5000
    assert row["to_address"] is None
    assert row["value_eth"] == Decimal("1e-18")


def test_commits_only_flushed_offsets(tmp_path):
    h = Harness(tmp_path, flush_rows=2)
    h.archive.add(0, 10, DAY1, message(1))
    h.archive.add(1, 50, DAY1, message(2))
    assert (h.commits, h.files()) == ([], [])
    h.archive.add(0, 11, DAY1, message(3))
    assert h.commits == [(0, 12)]


def test_flushes_by_age_and_by_day(tmp_path):
    h = Harness(tmp_path, flush_seconds=60)
    h.archive.add(0, 0, DAY1, message(1))
    h.archive.add(0, 1, DAY2, message(2))
    assert h.commits == [(0, 1)]
    h.now = 59
    h.archive.flush_due()
    assert len(h.commits) == 1
    h.now = 60
    h.archive.flush_due()
    assert h.files() == ["dt=2026-12-16/part-0-000000000000000.parquet",
                         "dt=2026-12-17/part-0-000000000000001.parquet"]


def test_crash_between_write_and_commit_leaves_no_gap_or_duplicate(tmp_path):
    def failing_commit(partition, offset):
        raise RuntimeError("broker down")

    crashed = Archive(tmp_path, failing_commit, flush_rows=5, flush_seconds=3600)
    with pytest.raises(RuntimeError):
        for offset in range(5):
            crashed.add(0, offset, DAY1, message(offset))
    assert Harness(tmp_path).offsets() == [0, 1, 2, 3, 4]

    # 재시작하면 오프셋 0부터 다시 읽는다. 이번에는 파일 경계가 달라도 결과는 같아야 한다.
    h = Harness(tmp_path, flush_rows=3)
    for offset in range(6):
        h.archive.add(0, offset, DAY1, message(offset))
    assert h.offsets() == [0, 1, 2, 3, 4, 5]


@pytest.mark.parametrize("payload", [
    b"not json", b"", None, b"[]", message(1, txHash=None), message(1, gas="abc"),
    message(1, valueEth=10**30), message(1, nonce=2**64),
])
def test_keeps_bad_messages_aside_and_continues(tmp_path, payload):
    h = Harness(tmp_path, flush_rows=3)
    h.archive.add(0, 0, DAY1, message(0))
    h.archive.add(0, 1, DAY1, payload)
    h.archive.add(0, 2, DAY1, message(2))
    assert h.offsets() == [0, 2]
    assert h.commits == [(0, 3)]
    rejected = json.loads((tmp_path / "_rejected" / "part-0-000000000000000.jsonl").read_text())
    assert rejected["offset"] == 1
