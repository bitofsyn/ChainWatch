import type { AdminSection } from "../lib/router";
import { useAuth } from "../contexts/AuthContext";
import { DataState } from "../components/DataState";
import { AdminUsersSection } from "./admin/AdminUsersSection";
import { useFeatureFlags } from "../hooks/useFeatureFlags";
import { AdminDashboard } from "./admin/AdminDashboard";
import { AdminCollection } from "./admin/AdminCollection";
import { AdminPipeline } from "./admin/AdminPipeline";
import { AdminReanalysis } from "./admin/AdminReanalysis";
import { AdminPolicies } from "./admin/AdminPolicies";
import { AdminAuditLogs } from "./admin/AdminAuditLogs";

const SECTION_ITEMS: { section: AdminSection; path: string; label: string; adminOnly?: boolean }[] = [
  // 관리자가 바꿀 수 있는 것
  { section: "dashboard", path: "/admin", label: "개요", adminOnly: true },
  { section: "collection", path: "/admin/collection", label: "수집·알림", adminOnly: true },
  { section: "policies", path: "/admin/policies", label: "탐지 기준" },
  { section: "users", path: "/admin/users", label: "사용자 관리", adminOnly: true },
  { section: "audit", path: "/admin/audit", label: "감사 로그", adminOnly: true },
  // 상태 확인과 보조 작업
  { section: "pipeline", path: "/admin/pipeline", label: "파이프라인 상태" },
  { section: "analysis", path: "/admin/analysis", label: "AI 재분석" }
];

interface AdminPageProps {
  section: AdminSection;
}

export function AdminPage({ section }: AdminPageProps) {
  const { isAdmin } = useAuth();

  // 익명 접근은 App의 라우트 가드가 #/login으로 보낸다.
  // ADMIN 전용 섹션에 ANALYST가 직접 진입하면 각 섹션이 forbidden 패널을 보여준다.
  // AI 분석 서버가 없는 배포에서는 쓸 수 없는 재분석 탭을 메뉴에서 뺀다.
  const aiOff = useFeatureFlags().aiEnabled === false;
  const visibleSections = SECTION_ITEMS.filter(
    (item) => (!item.adminOnly || isAdmin) && !(item.section === "analysis" && aiOff)
  );

  return (
    <>
      <section className="page-head">
        <div>
          <p className="eyebrow">{isAdmin ? "운영 설정" : "운영 콘솔"}</p>
          <h1>{SECTION_ITEMS.find((item) => item.section === section)?.label}</h1>
        </div>
      </section>

      <nav className="sub-nav" aria-label="운영 메뉴">
        {visibleSections.map((item) => (
          <a
            key={item.section}
            href={`#${item.path}`}
            className={`nav-link ${section === item.section ? "active" : ""}`}
          >
            {item.label}
          </a>
        ))}
      </nav>

      {section === "dashboard" ? isAdmin ? <AdminDashboard /> : <AdminOnlyNotice /> : null}
      {section === "collection" ? isAdmin ? <AdminCollection /> : <AdminOnlyNotice /> : null}
      {section === "pipeline" ? <AdminPipeline /> : null}
      {section === "analysis" ? (
        aiOff ? (
          <div className="empty-state">
            이 환경에는 AI 분석 서버가 연결되어 있지 않아 재분석을 실행할 수 없습니다. 탐지와 이벤트 처리는
            AI 없이 그대로 동작합니다.
          </div>
        ) : (
          <AdminReanalysis />
        )
      ) : null}
      {section === "policies" ? <AdminPolicies /> : null}
      {section === "audit" ? <AdminAuditLogs /> : null}
      {section === "users" ? <AdminUsersSection /> : null}
    </>
  );
}

function AdminOnlyNotice() {
  return (
    <DataState
      unauthorized
      unauthorizedMessage="이 화면은 관리자만 사용할 수 있습니다. 분석가는 탐지 기준 조회, 파이프라인 상태, AI 재분석을 사용할 수 있습니다."
    />
  );
}
