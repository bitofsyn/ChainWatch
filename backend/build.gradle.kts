plugins {
    id("java")
    id("jacoco")
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.chainwatch"
version = "0.0.1-SNAPSHOT"

// Spring Boot 4.2.0의 기본 Tomcat 11.0.27은 CVE-2026-118028의 영향권이다.
// BOM 속성을 올려 embed 모듈 전체를 Apache의 수정 버전으로 맞춘다.
extra["tomcat.version"] = "11.0.29"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // WebFlux 는 HTTP 클라이언트(WebClient)로만 쓴다
    implementation("org.springframework.boot:spring-boot-starter-webclient")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.web3j:core:5.0.3") {
        // AWS KMS 로 거래에 서명할 때만 쓰는 SDK(약 15MB). 이 앱은 블록 조회만 한다.
        exclude(group = "software.amazon.awssdk")
    }
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.0")
    implementation("io.jsonwebtoken:jjwt-api:0.13.0")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.13.0")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.13.0")

    // web3j, kafka-clients 가 가져오는 라이브러리의 보안 패치 버전
    constraints {
        implementation("org.bouncycastle:bcprov-jdk18on:1.87")
        implementation("org.xerial.snappy:snappy-java:1.1.10.12")
        implementation("at.yawk.lz4:lz4-java:1.16.0")
        implementation("io.vertx:vertx-core:4.5.38")
    }

    runtimeOnly("org.springframework.boot:spring-boot-h2console")
    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")
    // 스키마 변경 이력 관리. H2 기본 구성에서는 꺼 두고 PostgreSQL 구성에서만 켠다(spring.flyway.enabled).
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 커버리지는 추세를 보려는 것이라 기준 미달로 빌드를 깨지 않는다. 리포트: build/reports/jacoco/test
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required = true
        html.required = true
    }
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
