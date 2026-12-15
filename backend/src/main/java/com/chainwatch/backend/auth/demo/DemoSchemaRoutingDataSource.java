package com.chainwatch.backend.auth.demo;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * 연결을 꺼낼 때 {@link DemoDataContext}에 맞춰 기본 스키마를 정한다.
 *
 * <p>체험 요청이면 체험 스키마로 돌리고, 체험 요청에 쓰였던 연결이 운영 요청에 다시 나오면
 * 운영 스키마로 되돌린다. 운영 요청만 오가는 연결에는 아무 문장도 보내지 않으므로 평소 비용이 없다.
 * 쿼리를 바꾸지 않고 연결 단위로 나누기 때문에, 새 기능이 추가돼도 체험 데이터가 운영 쪽으로 새지 않는다.
 *
 * <p>연결 풀러(PgBouncer 트랜잭션 모드)를 거치면 세션 설정이 다른 연결로 새어 이 방식이 깨진다.
 * 그런 구성은 {@link DemoDataService}가 감지해 둘러보기 자체를 끈다.
 */
public class DemoSchemaRoutingDataSource extends DelegatingDataSource {

    /** 체험 스키마로 돌린 물리 연결. 풀이 연결을 버리면 함께 사라지도록 약한 참조로 둔다. */
    private final Set<Connection> routed = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private volatile Boolean postgres;

    public DemoSchemaRoutingDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return route(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return route(super.getConnection(username, password));
    }

    private Connection route(Connection connection) throws SQLException {
        String schema = DemoDataContext.currentSchema();
        try {
            Connection physical = physical(connection);
            if (schema != null) {
                execute(connection, isPostgres(connection)
                        ? "SET search_path TO " + schema
                        : "SET SCHEMA " + schema);
                routed.add(physical);
            } else if (routed.contains(physical)) {
                execute(connection, isPostgres(connection) ? "RESET search_path" : "SET SCHEMA PUBLIC");
                // 되돌리기에 성공한 뒤에만 지운다. 실패하면 다음에 꺼낼 때 다시 되돌린다.
                routed.remove(physical);
            }
            return connection;
        } catch (SQLException | RuntimeException failure) {
            connection.close();
            throw failure;
        }
    }

    private static Connection physical(Connection connection) throws SQLException {
        // HikariCP 프록시는 꺼낼 때마다 새 객체라서, 실제 연결을 기준으로 상태를 기억한다.
        return connection.isWrapperFor(Connection.class) ? connection.unwrap(Connection.class) : connection;
    }

    private boolean isPostgres(Connection connection) throws SQLException {
        Boolean known = postgres;
        if (known == null) {
            known = connection.getMetaData().getDatabaseProductName().toLowerCase().contains("postgres");
            postgres = known;
        }
        return known;
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
