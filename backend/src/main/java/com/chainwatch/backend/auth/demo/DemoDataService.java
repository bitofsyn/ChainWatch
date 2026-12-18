package com.chainwatch.backend.auth.demo;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import java.util.HashMap;
import org.hibernate.engine.config.spi.ConfigurationService;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.tool.schema.SourceType;
import org.hibernate.tool.schema.TargetType;
import org.hibernate.tool.schema.internal.ExceptionHandlerHaltImpl;
import org.hibernate.tool.schema.spi.ContributableMatcher;
import org.hibernate.tool.schema.spi.ExecutionOptions;
import org.hibernate.tool.schema.spi.SchemaManagementTool;
import org.hibernate.tool.schema.spi.SchemaManagementToolCoordinator;
import org.hibernate.tool.schema.spi.ScriptSourceInput;
import org.hibernate.tool.schema.spi.ScriptTargetOutput;
import org.hibernate.tool.schema.spi.SourceDescriptor;
import org.hibernate.tool.schema.spi.TargetDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 둘러보기 전용 체험 스키마를 만들고 매일 새로 고친다.
 *
 * <p>만드는 순서
 * <ol>
 *   <li>임시 스키마(demo_build)에 엔티티 정의 그대로 테이블을 만든다(Hibernate SchemaExport).</li>
 *   <li>운영 데이터에서 최근 탐지 이벤트와 그 거래·처리 이력·AI 리포트, 설정 값만 복사한다.
 *       감사 로그·세션·알림 이력·정책 제안·비밀번호 관련 데이터는 복사하지 않는다.</li>
 *   <li>한 번에 기존 체험 스키마와 바꿔 끼운다. 만드는 도중에 실패하면 기존 체험 데이터가 그대로 남는다.</li>
 * </ol>
 */
@Service
public class DemoDataService {

    static final String BUILD_SCHEMA = "demo_build";

    private static final Logger log = LoggerFactory.getLogger(DemoDataService.class);
    /** 비밀번호 대신 넣는 값. 어떤 인코더 형식과도 맞지 않아 이 사본으로는 로그인할 수 없다. */
    private static final String UNUSABLE_PASSWORD = "'!demo-copy'";

    private final DataSource dataSource;
    private final HibernateMetadataCapture hibernate;
    private final DemoLoginProperties properties;

    private volatile boolean safeConnection;
    private volatile boolean available;

    public DemoDataService(DataSource dataSource, HibernateMetadataCapture hibernate, DemoLoginProperties properties) {
        this.dataSource = dataSource;
        this.hibernate = hibernate;
        this.properties = properties;
    }

    /** 체험 세션을 받아도 되는지. 꺼져 있거나 체험 데이터가 아직 없거나 연결 방식이 안전하지 않으면 false. */
    public boolean isAvailable() {
        return properties.loginEnabled() && safeConnection && available;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void prepareOnStartup() {
        if (!properties.loginEnabled()) {
            return;
        }
        safeConnection = !usesTransactionPooler();
        if (!safeConnection) {
            log.error("[DEMO_DATA] demo login disabled: the datasource goes through a connection pooler "
                    + "(PgBouncer transaction mode), so per-connection schema routing would not be isolated. "
                    + "Use a direct connection URL to enable it.");
            return;
        }
        available = schemaExists(DemoDataContext.SCHEMA);
        try {
            reset();
        } catch (RuntimeException failure) {
            log.error("[DEMO_DATA] initial demo data build failed (existing demo data kept: {})", available, failure);
        }
    }

    /** 매일 04시(한국 시간)에 체험 중 바뀐 상태·코멘트를 지우고 최신 운영 데이터로 다시 만든다. */
    @Scheduled(cron = "${chainwatch.demo.reset-cron:0 0 4 * * *}", zone = "Asia/Seoul")
    public void scheduledReset() {
        if (!properties.loginEnabled() || !safeConnection) {
            return;
        }
        try {
            reset();
        } catch (RuntimeException failure) {
            log.error("[DEMO_DATA] scheduled demo data reset failed; keeping the previous copy", failure);
        }
    }

    public synchronized void reset() {
        long started = System.currentTimeMillis();
        try {
            executeAll(List.of(
                    "DROP SCHEMA IF EXISTS " + BUILD_SCHEMA + " CASCADE",
                    "CREATE SCHEMA " + BUILD_SCHEMA));
            createTables();
            Map<String, Integer> copied = copyData();
            swapIn();
            available = true;
            log.info("[DEMO_DATA] demo data rebuilt in {} ms: {}", System.currentTimeMillis() - started, copied);
        } catch (SQLException failure) {
            throw new IllegalStateException("Demo data rebuild failed", failure);
        }
    }

    private void createTables() {
        // 이 범위에서 꺼내는 연결은 demo_build 스키마를 기본으로 쓰므로, 테이블이 그 안에 만들어진다.
        try (DemoDataContext.Scope ignored = DemoDataContext.open(BUILD_SCHEMA)) {
            ServiceRegistry registry = hibernate.serviceRegistry();
            Map<String, Object> settings = new HashMap<>(registry.requireService(ConfigurationService.class).getSettings());
            ExecutionOptions options =
                    SchemaManagementToolCoordinator.buildExecutionOptions(settings, ExceptionHandlerHaltImpl.INSTANCE);
            registry.requireService(SchemaManagementTool.class).getSchemaCreator(settings).doCreation(
                    hibernate.metadata(), options, ContributableMatcher.ALL,
                    new SourceDescriptor() {
                        @Override
                        public SourceType getSourceType() {
                            return SourceType.METADATA;
                        }

                        @Override
                        public ScriptSourceInput getScriptSourceInput() {
                            return null;
                        }
                    },
                    new TargetDescriptor() {
                        @Override
                        public EnumSet<TargetType> getTargetTypes() {
                            return EnumSet.of(TargetType.DATABASE);
                        }

                        @Override
                        public ScriptTargetOutput getScriptTargetOutput() {
                            return null;
                        }
                    });
        }
    }

    private Map<String, Integer> copyData() throws SQLException {
        String events = "SELECT id FROM public.detection_events ORDER BY detected_at DESC, id DESC FETCH FIRST "
                + Math.max(1, properties.eventLimit()) + " ROWS ONLY";
        String recentTransactions = "SELECT id FROM public.transactions ORDER BY id DESC FETCH FIRST "
                + Math.max(0, properties.recentTransactionLimit()) + " ROWS ONLY";

        // 외래 키 순서대로 복사한다. 여기 없는 테이블(감사 로그·세션·알림·정책 제안·비밀번호 이력 등)은 빈 채로 둔다.
        Map<String, CopyRule> rules = new LinkedHashMap<>();
        rules.put("user_accounts", new CopyRule(null, Map.of(
                "password_hash", UNUSABLE_PASSWORD,
                "current_password_fingerprint", "NULL")));
        // 웹훅 주소는 그 자체가 비밀이다. 둘러보기 사본에는 넣지 않는다(체험 중 알림이 실제 채널로 나가지도 않게).
        rules.put("operational_settings", new CopyRule(null, Map.of(
                "slack_webhook_url", "NULL",
                "discord_webhook_url", "NULL")));
        rules.put("detection_threshold_settings", CopyRule.all());
        rules.put("sanctioned_addresses", CopyRule.all());
        rules.put("collector_state", CopyRule.all());
        rules.put("transactions", CopyRule.where(
                "id IN (SELECT transaction_id FROM public.detection_events WHERE id IN (" + events + "))"
                        + " OR id IN (" + recentTransactions + ")"));
        rules.put("detection_events", CopyRule.where("id IN (" + events + ")"));
        rules.put("event_activities", CopyRule.where("event_id IN (" + events + ")"));
        rules.put("ai_analysis_reports", CopyRule.where("detection_event_id IN (" + events + ")"));

        Map<String, Integer> copied = new LinkedHashMap<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            Set<String> buildTables = tables(meta, BUILD_SCHEMA);
            for (Map.Entry<String, CopyRule> entry : rules.entrySet()) {
                String table = entry.getKey();
                if (!buildTables.contains(table)) {
                    continue;
                }
                List<Column> target = columns(meta, BUILD_SCHEMA, table);
                Set<String> source = new LinkedHashSet<>();
                columns(meta, "public", table).forEach(column -> source.add(column.name()));
                List<String> names = new ArrayList<>();
                List<String> values = new ArrayList<>();
                for (Column column : target) {
                    String override = entry.getValue().overrides().get(column.name());
                    if (override != null) {
                        names.add(column.name());
                        values.add(override);
                    } else if (source.contains(column.name())) {
                        names.add(column.name());
                        values.add(column.name());
                    }
                }
                if (names.isEmpty()) {
                    continue;
                }
                String sql = "INSERT INTO " + BUILD_SCHEMA + "." + table + " (" + String.join(", ", names) + ")"
                        + " SELECT " + String.join(", ", values) + " FROM public." + table
                        + (entry.getValue().where() == null ? "" : " WHERE " + entry.getValue().where());
                try (Statement statement = connection.createStatement()) {
                    copied.put(table, statement.executeUpdate(sql));
                }
                restartIdentity(connection, table, target);
            }
        }
        return copied;
    }

    /** 복사한 id 다음 값부터 새 행을 만들도록 자동 증가 값을 맞춘다. 그대로 두면 체험 중 새 코멘트가 id 충돌로 실패한다. */
    private static void restartIdentity(Connection connection, String table, List<Column> columns) throws SQLException {
        for (Column column : columns) {
            if (!column.autoIncrement()) {
                continue;
            }
            long next;
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COALESCE(MAX(" + column.name() + "), 0) + 1 FROM "
                         + BUILD_SCHEMA + "." + table)) {
                rs.next();
                next = rs.getLong(1);
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + BUILD_SCHEMA + "." + table + " ALTER COLUMN " + column.name()
                        + " RESTART WITH " + next);
            }
        }
    }

    private void swapIn() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + DemoDataContext.SCHEMA + " CASCADE");
                statement.execute("ALTER SCHEMA " + BUILD_SCHEMA + " RENAME TO " + DemoDataContext.SCHEMA);
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    private boolean schemaExists(String schema) {
        try (Connection connection = dataSource.getConnection();
             ResultSet rs = connection.getMetaData().getSchemas()) {
            while (rs.next()) {
                if (schema.equalsIgnoreCase(rs.getString("TABLE_SCHEM"))) {
                    return true;
                }
            }
            return false;
        } catch (SQLException failure) {
            log.warn("[DEMO_DATA] could not check whether the demo schema exists", failure);
            return false;
        }
    }

    /** Neon 풀러 주소(-pooler)나 PgBouncer 기본 포트(6432)를 쓰면 연결 단위 스키마 전환을 믿을 수 없다. */
    private boolean usesTransactionPooler() {
        try {
            if (!dataSource.isWrapperFor(HikariDataSource.class)) {
                return false;
            }
            String url = dataSource.unwrap(HikariDataSource.class).getJdbcUrl();
            if (url == null) {
                return false;
            }
            String lower = url.toLowerCase(Locale.ROOT);
            return lower.contains("-pooler.") || lower.contains(":6432/") || lower.contains("pgbouncer=true");
        } catch (SQLException failure) {
            return true;
        }
    }

    private void executeAll(List<String> statements) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static Set<String> tables(DatabaseMetaData meta, String schema) throws SQLException {
        Set<String> names = new LinkedHashSet<>();
        try (ResultSet rs = meta.getTables(null, identifier(meta, schema), "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                names.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static List<Column> columns(DatabaseMetaData meta, String schema, String table) throws SQLException {
        List<Column> columns = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(null, identifier(meta, schema), identifier(meta, table), null)) {
            while (rs.next()) {
                columns.add(new Column(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                        "YES".equalsIgnoreCase(rs.getString("IS_AUTOINCREMENT"))));
            }
        }
        return columns;
    }

    private static String identifier(DatabaseMetaData meta, String name) throws SQLException {
        return meta.storesUpperCaseIdentifiers() ? name.toUpperCase(Locale.ROOT) : name.toLowerCase(Locale.ROOT);
    }

    private record Column(String name, boolean autoIncrement) {
    }

    private record CopyRule(String where, Map<String, String> overrides) {
        static CopyRule all() {
            return new CopyRule(null, Map.of());
        }

        static CopyRule where(String where) {
            return new CopyRule(where, Map.of());
        }
    }
}
