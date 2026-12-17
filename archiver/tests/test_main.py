import threading
from types import SimpleNamespace

from confluent_kafka import OFFSET_BEGINNING, TopicPartition

from app import main
from app.config import Settings
from tests.test_archive import DAY1, message


class FakeConsumer:
    def __init__(self, committed, offsets, stop):
        self._committed, self._offsets, self._stop = committed, offsets, stop
        self.assigned, self.commits, self.closed = [], [], False

    def list_topics(self, topic, timeout):
        return SimpleNamespace(topics={topic: SimpleNamespace(error=None, partitions={0: None, 1: None})})

    def committed(self, partitions, timeout):
        return [TopicPartition(tp.topic, tp.partition, self._committed.get(tp.partition, -1001)) for tp in partitions]

    def assign(self, partitions):
        self.assigned = [(tp.partition, tp.offset) for tp in partitions]

    def consume(self, num_messages, timeout):
        self._stop.set()
        return [SimpleNamespace(error=lambda: None, partition=lambda: 0, offset=lambda o=o: o,
                                timestamp=lambda: (1, DAY1), value=lambda o=o: message(o)) for o in self._offsets]

    def commit(self, offsets, asynchronous):
        self.commits += [(tp.partition, tp.offset) for tp in offsets]
        return offsets

    def close(self):
        self.closed = True


def start(monkeypatch, tmp_path, committed, offsets, **settings):
    stop = threading.Event()
    consumer = FakeConsumer(committed, offsets, stop)
    monkeypatch.setattr(main, "Consumer", lambda config: consumer)
    main.run(Settings(output_dir=tmp_path / "out", heartbeat_file=tmp_path / "beat",
                      **{"min_free_gb": 0, "flush_rows": 2} | settings), stop)
    return consumer


def test_resumes_from_committed_offset(monkeypatch, tmp_path):
    consumer = start(monkeypatch, tmp_path, {0: 5}, [5, 6, 7])
    assert consumer.assigned == [(0, 5), (1, OFFSET_BEGINNING)]
    assert consumer.commits == [(0, 7)]  # 7번은 아직 저장 전이라 커밋하지 않는다
    assert consumer.closed and (tmp_path / "beat").exists()


def test_reports_messages_lost_to_retention(monkeypatch, tmp_path, caplog):
    start(monkeypatch, tmp_path, {0: 5}, [9, 10])
    assert "offset=5~8" in caplog.text


def test_stops_reading_when_disk_is_low(monkeypatch, tmp_path):
    stop = threading.Event()
    consumer = FakeConsumer({}, [1, 2], stop)
    monkeypatch.setattr(main, "Consumer", lambda config: consumer)
    monkeypatch.setattr(stop, "wait", lambda seconds: stop.set())
    main.run(Settings(output_dir=tmp_path / "out", heartbeat_file=tmp_path / "beat", min_free_gb=1e9), stop)
    assert consumer.commits == [] and not (tmp_path / "beat").exists()
