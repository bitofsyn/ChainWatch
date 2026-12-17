"""환경변수로 받는 설정."""

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Settings:
    bootstrap_servers: str = "kafka:9092"
    topic: str = "chainwatch.raw-transactions"
    group_id: str = "chainwatch-archiver"
    output_dir: Path = Path("/data/transactions")
    # 파티션마다 이 건수가 차거나 이 시간이 지나면 파일 하나로 저장한다.
    flush_rows: int = 50_000
    flush_seconds: int = 3600
    # 디스크 여유가 이보다 작으면 읽기를 멈추고 기다린다(다른 서비스의 디스크를 지킨다).
    min_free_gb: float = 20.0
    heartbeat_file: Path = Path("/tmp/archiver-heartbeat")

    @classmethod
    def from_env(cls) -> "Settings":
        env = os.environ.get
        settings = cls(
            bootstrap_servers=env("ARCHIVER_BOOTSTRAP_SERVERS", cls.bootstrap_servers),
            topic=env("ARCHIVER_TOPIC", cls.topic),
            group_id=env("ARCHIVER_GROUP_ID", cls.group_id),
            output_dir=Path(env("ARCHIVER_OUTPUT_DIR", str(cls.output_dir))),
            flush_rows=int(env("ARCHIVER_FLUSH_ROWS", str(cls.flush_rows))),
            flush_seconds=int(env("ARCHIVER_FLUSH_SECONDS", str(cls.flush_seconds))),
            min_free_gb=float(env("ARCHIVER_MIN_FREE_GB", str(cls.min_free_gb))),
            heartbeat_file=Path(env("ARCHIVER_HEARTBEAT_FILE", str(cls.heartbeat_file))),
        )
        if settings.flush_rows < 1 or settings.flush_seconds < 1:
            raise ValueError("ARCHIVER_FLUSH_ROWS 와 ARCHIVER_FLUSH_SECONDS 는 1 이상이어야 합니다")
        return settings
