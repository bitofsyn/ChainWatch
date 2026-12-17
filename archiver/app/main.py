"""raw-transactions 토픽을 읽어 Parquet 로 보관하는 상시 실행 프로세스."""

import logging
import shutil
import signal
import threading

from confluent_kafka import OFFSET_BEGINNING, Consumer, KafkaException, TopicPartition

from app.archive import Archive
from app.config import Settings

log = logging.getLogger("archiver")


def assign_partitions(consumer: Consumer, topic: str) -> dict[int, int]:
    """모든 파티션을 직접 할당하고, 이어 읽을 오프셋을 돌려준다(커밋한 적이 없으면 넣지 않는다)."""
    metadata = consumer.list_topics(topic, timeout=30).topics[topic]
    if metadata.error is not None:
        raise KafkaException(metadata.error)
    if not metadata.partitions:
        raise RuntimeError(f"토픽에 파티션이 없습니다: {topic}")
    committed = consumer.committed([TopicPartition(topic, p) for p in sorted(metadata.partitions)], timeout=30)
    resume = {}
    for tp in committed:
        if tp.error is not None:
            raise KafkaException(tp.error)
        if tp.offset >= 0:
            resume[tp.partition] = tp.offset
    consumer.assign([
        TopicPartition(topic, tp.partition, resume.get(tp.partition, OFFSET_BEGINNING)) for tp in committed
    ])
    log.info("시작: topic=%s partitions=%d resume=%s", topic, len(committed), resume or "처음부터")
    return resume


def run(settings: Settings, stop: threading.Event) -> None:
    consumer = Consumer({
        "bootstrap.servers": settings.bootstrap_servers,
        "group.id": settings.group_id,
        "enable.auto.commit": False,
        "auto.offset.reset": "earliest",
        "queued.max.messages.kbytes": 16384,
    })

    def commit(partition: int, next_offset: int) -> None:
        result = consumer.commit(
            offsets=[TopicPartition(settings.topic, partition, next_offset)], asynchronous=False)
        for tp in result:
            if tp.error is not None:
                raise KafkaException(tp.error)

    try:
        expected = assign_partitions(consumer, settings.topic)
        settings.output_dir.mkdir(parents=True, exist_ok=True)
        archive = Archive(settings.output_dir, commit, settings.flush_rows, settings.flush_seconds)
        while not stop.is_set():
            free_gb = shutil.disk_usage(settings.output_dir).free / 1e9
            if free_gb < settings.min_free_gb:
                # 하트비트를 갱신하지 않아 컨테이너가 unhealthy 로 보인다. 공간이 생기면 이어서 읽는다.
                log.error("디스크 여유 %.1fGB < %.1fGB, 저장을 멈추고 기다립니다", free_gb, settings.min_free_gb)
                stop.wait(60)
                continue
            for message in consumer.consume(num_messages=500, timeout=1.0):
                if message.error() is not None:
                    raise KafkaException(message.error())
                partition, offset = message.partition(), message.offset()
                if offset > expected.get(partition, offset):
                    log.error("보관하기 전에 Kafka 에서 지워진 구간: partition=%d offset=%d~%d",
                              partition, expected[partition], offset - 1)
                expected[partition] = offset + 1
                archive.add(partition, offset, message.timestamp()[1], message.value())
            archive.flush_due()
            settings.heartbeat_file.touch()
        # 모으던 행은 커밋하지 않았으므로 버려도 다음 시작 때 같은 오프셋부터 다시 읽는다.
        log.info("종료")
    finally:
        consumer.close()


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s - %(message)s")
    stop = threading.Event()
    for name in (signal.SIGTERM, signal.SIGINT):
        signal.signal(name, lambda *_: stop.set())
    run(Settings.from_env(), stop)


if __name__ == "__main__":
    main()
