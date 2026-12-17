plugins {
    id("java")
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.chainwatch"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

// Spring Boot 3.5.16 이 정한 버전에 알려진 취약점이 있어 보안 패치 버전으로 올린 것.
// Spring Boot 를 올릴 때 기본 버전이 아래보다 높아졌으면 지운다(docs/security/README.md).
extra["tomcat.version"] = "10.1.63"
extra["netty.version"] = "4.1.142.Final"
extra["jackson-bom.version"] = "2.21.7"
extra["postgresql.version"] = "42.7.15"
extra["commons-lang3.version"] = "3.18.0"
extra["log4j2.version"] = "2.25.5"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.kafka:spring-kafka")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.web3j:core:4.14.0")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.10.2")
    implementation("io.jsonwebtoken:jjwt-api:0.13.0")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.13.0")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.13.0")

    // web3j, kafka-clients 가 가져오는 라이브러리의 보안 패치 버전
    constraints {
        implementation("org.bouncycastle:bcprov-jdk18on:1.87")
        implementation("org.xerial.snappy:snappy-java:1.1.10.12")
        implementation("at.yawk.lz4:lz4-java:1.16.0")
    }

    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.1")
    testImplementation("org.springframework.kafka:spring-kafka-test")
    testImplementation("org.springframework.security:spring-security-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // 테스트는 기본 설정의 Redis(localhost:6379)에 접속한다. 로컬에서 앱 스택이 떠 있을 때
    // 테스트 메시지가 실제 최신 피드 캐시에 섞이지 않도록 테스트 전용 키를 사용한다.
    systemProperty("chainwatch.feed.recent-transactions-key", "chainwatch:test:feed:transactions")
    systemProperty("chainwatch.feed.recent-events-key", "chainwatch:test:feed:events")
    // 로그인 실패 횟수가 실행 사이에 쌓여 테스트가 막히지 않도록 실행마다 다른 키를 쓴다.
    systemProperty("chainwatch.security.login-rate-limit.key-prefix",
            "chainwatch:test:login-attempts:${System.currentTimeMillis()}:")
    // JWT를 켠 테스트도 초기 계정으로 로그인한다. 운영 코드는 JWT 활성 상태에서 개발 기본값
    // ({noop}chainwatch)으로 계정을 만들지 않으므로, 같은 비밀번호("chainwatch")의 BCrypt 해시를 준다.
    val testPasswordHash = "{bcrypt}\$2y\$10\$fsP/xKJwwKsAFRq3LVW5J.1m6XPeQUHSRLkwaIa9ScuKnuDsW38Y6"
    systemProperty("chainwatch.security.admin-password", testPasswordHash)
    systemProperty("chainwatch.security.analyst-password", testPasswordHash)
}
