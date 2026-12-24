FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
RUN ./gradlew dependencies --no-daemon -q || true

# 테스트 코드만 바뀌었을 때 이미지를 다시 빌드하지 않도록 src/main 만 넣는다.
COPY src/main ./src/main
RUN ./gradlew bootJar --no-daemon -x test

# 실행 JAR을 app.jar + lib/로 풀어 둔다. JAR 안의 JAR을 읽는 비용이 없어지고,
# 아래에서 만드는 클래스 공유 아카이브(CDS)가 쓸 수 있는 형태가 된다.
RUN java -Djarmode=tools -jar build/libs/*.jar extract --destination extracted --application-filename app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app

# 기반 이미지에 아직 들어가지 않은 OS 보안 패치를 적용한다. 이 층은 캐시되므로,
# 보안 점검(Trivy)이 OS 패키지 취약점을 찾으면 날짜를 바꿔 다시 받는다.
ARG OS_PATCH_DATE=2026-12-17
# pebble 은 Ubuntu 기반 이미지에 딸려 오는 서비스 관리자로, 쓰지 않으면서 취약점만 남겨 지운다.
RUN echo "OS patches: $OS_PATCH_DATE" && apt-get update && apt-get upgrade -y \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* /usr/bin/pebble

COPY --from=build /app/extracted/ ./

# 무료 인스턴스(CPU 0.1개)는 잠들었다 깨어날 때마다 새로 기동하고, 그 시간의 대부분이 클래스를 읽고 검증하는 데 든다.
# 이미지를 만들 때 앱을 한 번 띄워(컨텍스트 초기화까지만, 내장 H2) 읽은 클래스를 아카이브로 저장해 두면
# 기동할 때는 그 아카이브를 메모리에 올리기만 한다. 로컬 측정(2026-12-04): 기동 5.4초 → 2.9초, 메모리는 늘지 않음.
# 아카이브는 실행할 JVM·클래스패스와 같아야 하므로 실행 이미지 안에서 만든다. 맞지 않으면 JVM이 아카이브 없이 기동한다.
# GC·힙 옵션은 운영(render.yaml의 JAVA_TOOL_OPTIONS)과 맞춘다.
RUN set -e; \
    [ -f "${JAVA_HOME}/lib/server/classes.jsa" ] || java -Xshare:dump; \
    SPRING_KAFKA_ADMIN_AUTO_CREATE=false MANAGEMENT_HEALTH_REDIS_ENABLED=false \
    CHAINWATCH_KAFKA_ENABLED=false CHAINWATCH_REDIS_ENABLED=false \
    CHAINWATCH_DETECTION_MODE=sync CHAINWATCH_NOTIFICATION_DEDUP_STORE=memory \
    java -XX:+UseSerialGC -Xmx192m -XX:TieredStopAtLevel=1 -Xlog:cds=error \
      -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh -jar app.jar \
      > /tmp/cds-training.log 2>&1 \
      || { cat /tmp/cds-training.log; exit 1; }; \
    test -s app.jsa || { cat /tmp/cds-training.log; echo "CDS archive was not created"; exit 1; }; \
    rm /tmp/cds-training.log

RUN useradd --system --no-create-home --shell /usr/sbin/nologin chainwatch
USER chainwatch

# 이 이미지를 만든 커밋. CD가 넣고, /api/health의 commit으로 나와 홈서버가 실행 중인 버전을 밖에서 확인할 수 있다.
# 커밋마다 값이 달라지므로 캐시되는 층 뒤에 둔다. Render는 RENDER_GIT_COMMIT을 따로 넣어 주므로 이 값을 쓰지 않는다.
ARG GIT_COMMIT=unknown
ENV CHAINWATCH_GIT_COMMIT=$GIT_COMMIT

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --retries=5 --start-period=40s \
  CMD curl -fs http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:SharedArchiveFile=app.jsa", "-jar", "app.jar"]
