package com.chainwatch.backend.common.health;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HealthController {

    /**
     * 실행 중인 빌드의 커밋. Render는 RENDER_GIT_COMMIT을 자동으로 넣어 준다.
     * CD는 이 값이 배포를 요청한 커밋과 같아질 때까지 기다려, 이전 인스턴스의 응답을 배포 완료로 착각하지 않는다.
     */
    private final String commit;

    /**
     * 이 프로세스가 시작된 시각. 같은 커밋을 다시 배포하면 commit만으로는 새 인스턴스인지 알 수 없으므로,
     * CD는 배포 요청 전의 값과 달라질 때까지도 기다린다.
     */
    private final Instant startedAt;

    /**
     * JVM이 시작된 뒤 요청을 받을 준비가 끝나기까지 걸린 시간(초). 준비가 끝나기 전에는 null이다.
     * 무료 인스턴스는 잠들었다 깨어날 때마다 새로 기동하므로, 방문자가 기다리는 시간이 곧 이 값이다.
     * 기동 시간을 줄이는 변경의 전후를 운영에서 비교할 수 있도록 응답에 싣는다.
     */
    private volatile Double startupSeconds;

    @Autowired
    public HealthController(@Value("${RENDER_GIT_COMMIT:${CHAINWATCH_GIT_COMMIT:unknown}}") String commit) {
        this(commit, Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()));
    }

    HealthController(String commit, Instant startedAt) {
        this.commit = commit;
        this.startedAt = startedAt;
    }

    @EventListener(ApplicationReadyEvent.class)
    void recordStartupTime() {
        recordStartupTime(ManagementFactory.getRuntimeMXBean().getUptime());
    }

    void recordStartupTime(long uptimeMillis) {
        startupSeconds = Math.round(uptimeMillis / 100.0) / 10.0;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", "chainwatch-backend");
        body.put("status", "UP");
        body.put("commit", commit);
        body.put("startedAt", startedAt.toString());
        if (startupSeconds != null) {
            body.put("startupSeconds", startupSeconds);
        }
        body.put("timestamp", Instant.now().toString());
        return body;
    }
}
