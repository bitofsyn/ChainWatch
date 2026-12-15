package com.chainwatch.backend.auth.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 로그인 화면의 "둘러보기" 버튼용 데모 계정. 계정이 없는 방문자가 비밀번호 없이
 * 조회자 또는 분석가 화면을 체험할 수 있게 한다. 관리자 데모는 제공하지 않는다.
 *
 * <p>체험 세션은 운영 데이터가 아니라 매일 새로 만드는 체험 스키마({@link DemoDataContext#SCHEMA})만 쓴다.
 *
 * @param loginEnabled 둘러보기 허용 여부
 * @param eventLimit 체험 스키마로 복사할 최근 탐지 이벤트 수
 * @param recentTransactionLimit 이벤트와 별도로 복사할 최근 거래 수(거래 목록 화면용)
 */
@ConfigurationProperties(prefix = "chainwatch.demo")
public record DemoLoginProperties(
        boolean loginEnabled,
        @DefaultValue("300") int eventLimit,
        @DefaultValue("500") int recentTransactionLimit
) {
}
