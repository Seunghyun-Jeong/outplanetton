package com.example.sns.dto;

/** 대화방 상단에 표시할 상대 */
public record ChatPartnerDto(Long partnerId, String partnerUsername, String partnerProfileImageUrl) {
}
