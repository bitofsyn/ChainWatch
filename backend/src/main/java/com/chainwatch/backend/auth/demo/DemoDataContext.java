package com.chainwatch.backend.auth.demo;

import java.util.regex.Pattern;

/**
 * 현재 스레드가 둘러보기(체험) 데이터를 보고 있는지 나타낸다.
 *
 * <p>값이 있으면 {@link DemoSchemaRoutingDataSource}가 이 스레드에서 꺼내는 DB 연결을
 * 해당 스키마로 돌린다. 체험 계정 요청 전체가 운영 데이터(public 스키마)와 분리된 사본만
 * 읽고 쓰게 되므로, 체험 중 바꾼 이벤트 상태·코멘트·감사 기록이 관리자 화면에 섞이지 않는다.
 */
public final class DemoDataContext {

    /** 체험 세션이 쓰는 스키마. 매일 새 사본으로 교체된다. */
    public static final String SCHEMA = "demo";

    private static final Pattern SCHEMA_NAME = Pattern.compile("[a-z_]{1,30}");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private DemoDataContext() {
    }

    /** 이 스레드가 쓰는 체험 스키마. 운영 데이터를 쓰면 null. */
    public static String currentSchema() {
        return CURRENT.get();
    }

    /** 체험 데이터를 쓰는 중이면 true. AI 호출·외부 전송처럼 DB 밖의 부수효과를 막는 데 쓴다. */
    public static boolean isActive() {
        return CURRENT.get() != null;
    }

    /** try-with-resources로 감싼 범위 안에서만 지정한 스키마를 쓴다. 끝나면 이전 값으로 돌아간다. */
    public static Scope open(String schema) {
        if (schema == null || !SCHEMA_NAME.matcher(schema).matches()) {
            throw new IllegalArgumentException("Invalid demo schema name: " + schema);
        }
        String previous = CURRENT.get();
        CURRENT.set(schema);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    /** 비동기 작업에 현재 값을 넘길 때 쓴다. 스키마가 없으면 그대로 실행한다. */
    public static Runnable propagate(Runnable task) {
        String schema = CURRENT.get();
        if (schema == null) {
            return task;
        }
        return () -> {
            try (Scope ignored = open(schema)) {
                task.run();
            }
        };
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
