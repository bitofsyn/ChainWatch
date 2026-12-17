package com.chainwatch.backend.common.web;

/**
 * 요청을 보낸 클라이언트 주소.
 *
 * @param value  IP 주소. 알 수 없으면 null
 * @param shared 여러 방문자가 함께 쓰는 주소라 한 사람을 가리키지 않으면 true
 */
public record ClientAddress(String value, boolean shared) {
}
