import json
from decimal import Decimal

import pyarrow as pa
import pytest

from app.records import INPUT_HEAD_CHARS, SCHEMA, _decimal, _int, _micros, to_row, to_table

# Archive.add 가 "저장할 수 없는 메시지"로 따로 남기는 예외들. 변환 실패가 이 밖의 예외면 보관이 멈춘다.
REJECTED = (ValueError, KeyError, TypeError, ArithmeticError, AttributeError, pa.ArrowException)

INT64_MAX = 2**63 - 1
WEI_MAX = 10**38 - 1  # decimal128(38, 0) 에 들어가는 가장 큰 값


def event(**overrides) -> bytes:
    """필수 값만 있는 메시지. '__del__' 을 주면 그 키를 아예 뺀다."""
    fields = {"txHash": "0xabc", "blockNumber": 26646273, "timestamp": 1797464903.5} | overrides
    return json.dumps({k: v for k, v in fields.items() if v != "__del__"}).encode()


def row(**overrides) -> dict:
    return to_row(event(**overrides), 3, 42)


@pytest.mark.parametrize("convert", [_decimal, _int, _micros])
def test_none_stays_none(convert):
    assert convert(None) is None


@pytest.mark.parametrize(("value", "expected"), [
    (0, Decimal(0)), ("0", Decimal(0)), (-5, Decimal(-5)), ("-0.000000000000000001", Decimal("-1E-18")),
    (" 12 ", Decimal(12)), ("1e3", Decimal(1000)), (10**40, Decimal(10**40)),
    (Decimal("1234567.123456789012345678"), Decimal("1234567.123456789012345678")),
])
def test_decimal_keeps_value_exactly(value, expected):
    assert _decimal(value) == expected


def test_decimal_from_float_is_not_rounded():
    # 그래서 to_row 는 JSON 소수를 float 을 거치지 않고 Decimal 로 읽는다
    assert _decimal(0.1) != Decimal("0.1")


@pytest.mark.parametrize("value", ["", "   ", "abc", "0x10", "1,000", [], {}, b"1"])
def test_decimal_rejects_malformed(value):
    with pytest.raises(REJECTED):
        _decimal(value)


@pytest.mark.parametrize(("value", "expected"), [
    (0, 0), ("0", 0), (-7, -7), ("-7", -7), (" 12 ", 12), (INT64_MAX + 1, INT64_MAX + 1), (10**30, 10**30),
    (Decimal("51140"), 51140), (1.9, 1), (-1.9, -1),  # 소수는 0 쪽으로 버린다
])
def test_int(value, expected):
    assert _int(value) == expected


@pytest.mark.parametrize("value", ["", "   ", "abc", "1.5", "0x10", [], {}, float("nan"), float("inf"), Decimal("NaN")])
def test_int_rejects_malformed(value):
    with pytest.raises(REJECTED):
        _int(value)


@pytest.mark.parametrize(("value", "expected"), [
    (0, 0), (1797464903, 1797464903_000000), (1797464903.5, 1797464903_500000),
    (Decimal("1797464903.123456"), 1797464903_123456), ("1797464903.123456", 1797464903_123456),
    # 마이크로초보다 작은 자리는 반올림하지 않고 버린다
    (Decimal("1797464903.1234569"), 1797464903_123456), (Decimal("0.0000009"), 0),
    (-1, -1_000_000), (Decimal("-0.5"), -500_000), (Decimal("-1.0000009"), -1_000_000),
    (10**20, 10**26),
])
def test_micros(value, expected):
    assert _micros(value) == expected


def test_micros_from_exact_text_does_not_lose_a_microsecond_like_float_would():
    assert int(1.000001 * 1_000_000) == 1_000_000  # float 곱셈은 마지막 자리를 잃는다
    assert _micros(Decimal("1.000001")) == _micros("1.000001") == 1_000_001


@pytest.mark.parametrize("value", ["", "   ", "abc", [], {}, Decimal("NaN"), Decimal("Infinity"), float("inf")])
def test_micros_rejects_malformed(value):
    with pytest.raises(REJECTED):
        _micros(value)


def test_to_row_maps_every_field():
    payload = event(
        collectedAt=1797464912.25, network="ethereum-mainnet", fromAddress="0xaa", toAddress="0xbb",
        contractAddress="0xcc", valueEth=1.5, gas=51140, gasPriceWei=3000000000, maxFeePerGasWei=10**21,
        maxPriorityFeePerGasWei=1, nonce=31, transactionType="EIP1559", inputData="0xa9059cbb",
    )
    assert to_row(payload, 3, 42) == {
        "tx_hash": "0xabc", "block_number": 26646273,
        "block_time": 1797464903_500000, "collected_at": 1797464912_250000,
        "network": "ethereum-mainnet", "from_address": "0xaa", "to_address": "0xbb", "contract_address": "0xcc",
        "value_eth": Decimal("1.5"), "gas_limit": 51140, "gas_price_wei": Decimal(3000000000),
        "max_fee_per_gas_wei": Decimal(10**21), "max_priority_fee_per_gas_wei": Decimal(1),
        "nonce": 31, "tx_type": "EIP1559", "input_head": "0xa9059cbb", "input_size": 4,
        "kafka_partition": 3, "kafka_offset": 42,
    }


def test_to_row_leaves_missing_optional_fields_empty():
    result = row()
    assert set(result) == set(SCHEMA.names)
    required = {"tx_hash", "block_number", "block_time", "kafka_partition", "kafka_offset"}
    assert {name for name, value in result.items() if value is not None} == required


def test_to_row_reads_json_fractions_without_float_rounding():
    payload = b'{"txHash": "0xabc", "blockNumber": 1, "timestamp": 1797464903.123456789, "valueEth": 0.1}'
    result = to_row(payload, 0, 0)
    assert result["value_eth"] == Decimal("0.1")
    assert result["block_time"] == 1797464903_123456


def test_to_row_accepts_numbers_sent_as_strings():
    result = row(blockNumber="26646273", timestamp="1797464903.5", gas="51140", nonce="31", valueEth="0.25")
    assert (result["block_number"], result["block_time"], result["gas_limit"], result["nonce"]) == (
        26646273, 1797464903_500000, 51140, 31)
    assert result["value_eth"] == Decimal("0.25")


@pytest.mark.parametrize(("input_data", "head", "size"), [
    (None, None, None),
    ("", "", 0),
    ("0x", "0x", 0),
    ("0xa9059cbb", "0xa9059cbb", 4),
    ("0xabc", "0xabc", 1),  # 홀수 자리는 온전한 바이트만 센다
    ("0x" + "ab" * 100, "0x" + "ab" * 100, 100),
    ("0x" + "ab" * 101, "0x" + "ab" * 100, 101),
    ("0x" + "ab" * 50_000, "0x" + "ab" * 100, 50_000),
])
def test_to_row_input_head_and_size(input_data, head, size):
    result = row(inputData=input_data)
    assert (result["input_head"], result["input_size"]) == (head, size)
    assert head is None or len(head) <= INPUT_HEAD_CHARS


@pytest.mark.parametrize("overrides", [
    {"txHash": "__del__"}, {"txHash": None}, {"txHash": ""},
    {"timestamp": "__del__"}, {"timestamp": None}, {"timestamp": ""}, {"timestamp": "어제"},
    {"blockNumber": "__del__"}, {"blockNumber": None}, {"blockNumber": ""}, {"blockNumber": "abc"},
    {"gas": ""}, {"gas": "abc"}, {"nonce": "1.5"}, {"valueEth": ""}, {"gasPriceWei": "abc"},
    {"collectedAt": ""}, {"inputData": 123},
])
def test_to_row_rejects_unusable_event(overrides):
    with pytest.raises(REJECTED):
        row(**overrides)


def test_to_row_says_which_required_value_is_empty():
    with pytest.raises(ValueError, match="txHash 또는 timestamp"):
        row(txHash="")
    with pytest.raises(ValueError, match="txHash 또는 timestamp"):
        row(timestamp=None)


def test_to_row_accepts_epoch_zero_and_negative_time():
    # 0 은 "비어 있음"이 아니라 유효한 시각이다
    assert row(timestamp=0)["block_time"] == 0
    assert row(timestamp=-1.5)["block_time"] == -1_500_000


@pytest.mark.parametrize("payload", [b"", b"not json", b"{", b"[]", b"null", b'"text"', b"12", b"\xff\xfe"])
def test_to_row_rejects_payload_that_is_not_a_json_object(payload):
    with pytest.raises(REJECTED):
        to_row(payload, 0, 0)


def test_to_table_uses_schema_and_drops_nothing():
    table = to_table([row(valueEth=1.5, gasPriceWei=WEI_MAX, gas=INT64_MAX, nonce=0), row()])
    assert table.schema.equals(SCHEMA)
    first, second = table.to_pylist()
    assert first["value_eth"] == Decimal("1.5")
    assert first["gas_price_wei"] == WEI_MAX
    assert first["gas_limit"] == INT64_MAX
    assert first["block_time"].timestamp() == 1797464903.5
    assert first["block_time"].utcoffset().total_seconds() == 0
    assert second["value_eth"] is None and second["input_head"] is None


def test_to_table_of_nothing_is_empty_with_schema():
    table = to_table([])
    assert table.num_rows == 0 and table.schema.equals(SCHEMA)


def test_to_table_keeps_negative_values():
    # 음수는 형식 오류가 아니라서 그대로 저장한다(걸러 내는 것은 탐지 쪽 일이다)
    table = to_table([row(valueEth=-1.5, gasPriceWei=-5, gas=-1, nonce=-1)])
    stored = table.to_pylist()[0]
    assert (stored["value_eth"], stored["gas_price_wei"], stored["gas_limit"], stored["nonce"]) == (
        Decimal("-1.5"), -5, -1, -1)


@pytest.mark.parametrize("overrides", [
    {"gasPriceWei": WEI_MAX + 1},  # 38자리를 넘는다
    {"maxFeePerGasWei": 10**40},
    {"gasPriceWei": 1.5},  # wei 는 정수여야 한다
    {"valueEth": 10**20},  # 정수부 20자리까지만 들어간다
    {"valueEth": "0.0000000000000000001"},  # 소수 19자리(wei 보다 작다)
    {"valueEth": "NaN"},
    {"gas": INT64_MAX + 1},
    {"nonce": 2**64},
    {"blockNumber": INT64_MAX + 1},
    {"timestamp": 10**20},  # 마이크로초가 int64 를 넘는다
])
def test_to_table_rejects_values_that_do_not_fit_instead_of_rounding(overrides):
    converted = row(**overrides)
    with pytest.raises(REJECTED):
        to_table([converted])


def test_to_table_fits_largest_values():
    table = to_table([row(valueEth=str(10**20 - 1) + "." + "9" * 18, maxFeePerGasWei=WEI_MAX, blockNumber=INT64_MAX)])
    stored = table.to_pylist()[0]
    assert stored["value_eth"] == Decimal(str(10**20 - 1) + "." + "9" * 18)
    assert stored["max_fee_per_gas_wei"] == WEI_MAX
    assert stored["block_number"] == INT64_MAX
