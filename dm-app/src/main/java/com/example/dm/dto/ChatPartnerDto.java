package com.example.dm.dto;

/**
 * 대화방 상단에 표시할 상대.
 * maxMessageLength는 화면의 입력 제한이다. 화면에 값을 따로 적지 않으려고 방을 열 때 같이 준다.
 */
public record ChatPartnerDto(Long partnerId, String partnerUsername, String partnerProfileImageUrl,
                             int maxMessageLength) {
}
