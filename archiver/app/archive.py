"""파티션별로 행을 모아 Parquet 파일로 저장하고, 저장이 끝난 만큼만 오프셋을 커밋한다.

파일 이름은 (파티션, 첫 오프셋)으로 정한다. 저장한 뒤 커밋하기 전에 죽으면 같은 오프셋부터
다시 읽어 같은 이름의 파일을 덮어쓰므로, 빠지거나 겹치는 행이 생기지 않는다.
"""

import json
import logging
import os
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import pyarrow as pa
import pyarrow.parquet as pq

from app.records import to_row, to_table

log = logging.getLogger(__name__)


@dataclass
class Buffer:
    day: str
    start_offset: int
    opened_at: float
    next_offset: int
    rows: list[dict[str, Any]] = field(default_factory=list)
    rejected: list[dict[str, Any]] = field(default_factory=list)

    @property
    def size(self) -> int:
        return len(self.rows) + len(self.rejected)


class Archive:
    def __init__(
        self,
        output_dir: Path,
        commit: Callable[[int, int], None],
        flush_rows: int,
        flush_seconds: int,
        clock: Callable[[], float] = time.monotonic,
    ):
        self._output_dir = output_dir
        self._commit = commit
        self._flush_rows = flush_rows
        self._flush_seconds = flush_seconds
        self._clock = clock
        self._buffers: dict[int, Buffer] = {}

    def add(self, partition: int, offset: int, timestamp_ms: int, payload: bytes | None) -> None:
        day = datetime.fromtimestamp(timestamp_ms / 1000, UTC).strftime("%Y-%m-%d")
        buffer = self._buffers.get(partition)
        if buffer is not None and buffer.day != day:
            self.flush(partition)
            buffer = None
        if buffer is None:
            buffer = Buffer(day, offset, self._clock(), offset)
            self._buffers[partition] = buffer

        try:
            row = to_row(payload or b"", partition, offset)
            to_table([row])
            buffer.rows.append(row)
        except (ValueError, KeyError, TypeError, ArithmeticError, AttributeError, pa.ArrowException) as error:
            # 형식이 잘못된 메시지 하나 때문에 보관이 멈추지 않도록 원문을 따로 남기고 넘어간다.
            log.warning("저장할 수 없는 메시지: partition=%d offset=%d (%s)", partition, offset, type(error).__name__)
            buffer.rejected.append({
                "partition": partition,
                "offset": offset,
                "error": repr(error),
                "payload": (payload or b"").decode("utf-8", "replace"),
            })
        buffer.next_offset = offset + 1

        if buffer.size >= self._flush_rows:
            self.flush(partition)

    def flush_due(self) -> None:
        now = self._clock()
        for partition, buffer in list(self._buffers.items()):
            if now - buffer.opened_at >= self._flush_seconds:
                self.flush(partition)

    def flush(self, partition: int) -> None:
        buffer = self._buffers[partition]
        name = f"part-{partition}-{buffer.start_offset:015d}"
        if buffer.rows:
            path = self._output_dir / f"dt={buffer.day}" / f"{name}.parquet"
            table = to_table(buffer.rows)
            _write_atomically(path, lambda f: pq.write_table(table, f, compression="zstd", compression_level=9))
            log.info("저장: %s rows=%d bytes=%d",
                     path.relative_to(self._output_dir), len(buffer.rows), path.stat().st_size)
        if buffer.rejected:
            lines = "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in buffer.rejected)
            _write_atomically(self._output_dir / "_rejected" / f"{name}.jsonl", lambda f: f.write(lines.encode()))
        # 파일이 디스크에 남은 뒤에만 커밋한다.
        self._commit(partition, buffer.next_offset)
        del self._buffers[partition]


def _write_atomically(path: Path, write: Callable[[Any], Any]) -> None:
    """임시 파일에 쓰고 이름을 바꿔, 조회하는 쪽이 쓰다 만 파일을 보지 않게 한다."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f".{path.name}.tmp")
    with open(temporary, "wb") as f:
        write(f)
        f.flush()
        os.fsync(f.fileno())
    os.replace(temporary, path)
    directory = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)
