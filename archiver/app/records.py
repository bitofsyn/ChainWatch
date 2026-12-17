"""raw-transactions 메시지(백엔드의 RawTransactionEvent JSON)를 Parquet 행으로 바꾼다."""

import json
from decimal import Decimal
from typing import Any

import pyarrow as pa

# 입력 데이터는 메시지 용량의 대부분을 차지하고 탐지에는 쓰지 않는다.
# 앞 100바이트(함수 선택자 4 + 인자 3개 96)면 ERC-20 transfer·transferFrom 을 나중에 해석할 수 있다.
INPUT_HEAD_BYTES = 100
INPUT_HEAD_CHARS = 2 + INPUT_HEAD_BYTES * 2

# 수수료 상한은 보낸 사람이 정하는 값이라 int64 를 넘을 수 있어 decimal 로 둔다.
WEI = pa.decimal128(38, 0)
TIME = pa.timestamp("us", tz="UTC")

SCHEMA = pa.schema([
    pa.field("tx_hash", pa.string(), nullable=False),
    pa.field("block_number", pa.int64(), nullable=False),
    pa.field("block_time", TIME, nullable=False),
    pa.field("collected_at", TIME),
    pa.field("network", pa.string()),
    pa.field("from_address", pa.string()),
    pa.field("to_address", pa.string()),
    pa.field("contract_address", pa.string()),
    pa.field("value_eth", pa.decimal128(38, 18)),
    pa.field("gas_limit", pa.int64()),
    pa.field("gas_price_wei", WEI),
    pa.field("max_fee_per_gas_wei", WEI),
    pa.field("max_priority_fee_per_gas_wei", WEI),
    pa.field("nonce", pa.int64()),
    pa.field("tx_type", pa.string()),
    pa.field("input_head", pa.string()),
    pa.field("input_size", pa.int32()),
    pa.field("kafka_partition", pa.int32(), nullable=False),
    pa.field("kafka_offset", pa.int64(), nullable=False),
])


def _decimal(value: Any) -> Decimal | None:
    return None if value is None else Decimal(value)


def _int(value: Any) -> int | None:
    return None if value is None else int(value)


def _micros(value: Any) -> int | None:
    """백엔드는 시각을 소수점 있는 epoch 초로 보낸다."""
    return None if value is None else int(Decimal(value) * 1_000_000)


def to_row(payload: bytes, partition: int, offset: int) -> dict[str, Any]:
    """메시지 하나를 행으로 바꾼다. 저장할 수 없는 메시지면 예외를 던진다."""
    event = json.loads(payload, parse_float=Decimal)
    input_data = event.get("inputData")
    row = {
        "tx_hash": event["txHash"],
        "block_number": int(event["blockNumber"]),
        "block_time": _micros(event["timestamp"]),
        "collected_at": _micros(event.get("collectedAt")),
        "network": event.get("network"),
        "from_address": event.get("fromAddress"),
        "to_address": event.get("toAddress"),
        "contract_address": event.get("contractAddress"),
        "value_eth": _decimal(event.get("valueEth")),
        "gas_limit": _int(event.get("gas")),
        "gas_price_wei": _decimal(event.get("gasPriceWei")),
        "max_fee_per_gas_wei": _decimal(event.get("maxFeePerGasWei")),
        "max_priority_fee_per_gas_wei": _decimal(event.get("maxPriorityFeePerGasWei")),
        "nonce": _int(event.get("nonce")),
        "tx_type": event.get("transactionType"),
        "input_head": None if input_data is None else input_data[:INPUT_HEAD_CHARS],
        "input_size": None if input_data is None else max(len(input_data) - 2, 0) // 2,
        "kafka_partition": partition,
        "kafka_offset": offset,
    }
    if not row["tx_hash"] or row["block_time"] is None:
        raise ValueError("txHash 또는 timestamp 가 비어 있습니다")
    return row


def to_table(rows: list[dict[str, Any]]) -> pa.Table:
    return pa.Table.from_pylist(rows, schema=SCHEMA)
