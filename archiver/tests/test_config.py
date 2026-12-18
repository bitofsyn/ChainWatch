import dataclasses
from pathlib import Path

import pytest

from app.config import Settings

NAMES = {
    "bootstrap_servers": "ARCHIVER_BOOTSTRAP_SERVERS", "topic": "ARCHIVER_TOPIC", "group_id": "ARCHIVER_GROUP_ID",
    "output_dir": "ARCHIVER_OUTPUT_DIR", "flush_rows": "ARCHIVER_FLUSH_ROWS",
    "flush_seconds": "ARCHIVER_FLUSH_SECONDS", "min_free_gb": "ARCHIVER_MIN_FREE_GB",
    "heartbeat_file": "ARCHIVER_HEARTBEAT_FILE",
}


@pytest.fixture(autouse=True)
def clean_env(monkeypatch):
    # 개발자 셸·CI 에 설정된 값이 섞이지 않게 한다
    for name in NAMES.values():
        monkeypatch.delenv(name, raising=False)


def test_every_setting_has_an_env_name():
    assert {f.name for f in dataclasses.fields(Settings)} == set(NAMES)


def test_defaults_without_env():
    settings = Settings.from_env()
    assert settings == Settings()
    assert dataclasses.asdict(settings) == {
        "bootstrap_servers": "kafka:9092", "topic": "chainwatch.raw-transactions", "group_id": "chainwatch-archiver",
        "output_dir": Path("/data/transactions"), "flush_rows": 50_000, "flush_seconds": 3600,
        "min_free_gb": 20.0, "heartbeat_file": Path("/tmp/archiver-heartbeat"),
    }
    assert isinstance(settings.flush_rows, int) and isinstance(settings.min_free_gb, float)


def test_env_overrides_every_setting(monkeypatch):
    values = {
        "bootstrap_servers": "broker-1:9092,broker-2:9092", "topic": "other.topic", "group_id": "other-group",
        "output_dir": "/mnt/archive", "flush_rows": "10", "flush_seconds": "60", "min_free_gb": "0.5",
        "heartbeat_file": "/run/beat",
    }
    for field, value in values.items():
        monkeypatch.setenv(NAMES[field], value)

    assert Settings.from_env() == Settings(
        bootstrap_servers="broker-1:9092,broker-2:9092", topic="other.topic", group_id="other-group",
        output_dir=Path("/mnt/archive"), flush_rows=10, flush_seconds=60, min_free_gb=0.5,
        heartbeat_file=Path("/run/beat"),
    )


@pytest.mark.parametrize("field", sorted(NAMES))
def test_one_override_leaves_the_rest_at_defaults(monkeypatch, field):
    monkeypatch.setenv(NAMES[field], "7")
    changed = {f for f, value in dataclasses.asdict(Settings.from_env()).items() if value != getattr(Settings, f)}
    assert changed == {field}


def test_smallest_allowed_values(monkeypatch):
    monkeypatch.setenv("ARCHIVER_FLUSH_ROWS", " 1 ")
    monkeypatch.setenv("ARCHIVER_FLUSH_SECONDS", "1")
    monkeypatch.setenv("ARCHIVER_MIN_FREE_GB", "0")  # 0 이면 디스크 여유 검사를 사실상 끈다
    settings = Settings.from_env()
    assert (settings.flush_rows, settings.flush_seconds, settings.min_free_gb) == (1, 1, 0.0)


@pytest.mark.parametrize("name", ["ARCHIVER_FLUSH_ROWS", "ARCHIVER_FLUSH_SECONDS"])
@pytest.mark.parametrize("value", ["0", "-1"])
def test_rejects_flush_limits_below_one(monkeypatch, name, value):
    # 0 이하면 메시지마다 파일을 만들거나 영영 저장하지 않게 된다
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError, match="1 이상"):
        Settings.from_env()


@pytest.mark.parametrize("name", ["ARCHIVER_FLUSH_ROWS", "ARCHIVER_FLUSH_SECONDS", "ARCHIVER_MIN_FREE_GB"])
@pytest.mark.parametrize("value", ["", "  ", "abc", "1,000", "10GB"])
def test_rejects_values_that_are_not_numbers(monkeypatch, name, value):
    # 빈 문자열도 기본값으로 돌아가지 않고 시작할 때 바로 실패한다
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError):
        Settings.from_env()


@pytest.mark.parametrize("name", ["ARCHIVER_FLUSH_ROWS", "ARCHIVER_FLUSH_SECONDS"])
@pytest.mark.parametrize("value", ["1.5", "1e3"])
def test_rejects_fractional_counts(monkeypatch, name, value):
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError):
        Settings.from_env()


def test_settings_cannot_be_changed_after_loading():
    with pytest.raises(dataclasses.FrozenInstanceError):
        Settings.from_env().flush_rows = 1
