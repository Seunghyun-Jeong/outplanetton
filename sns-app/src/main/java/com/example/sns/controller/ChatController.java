package com.example.sns.controller;

import com.example.sns.config.MyUserDetails;
import com.example.sns.dto.ChatSendRequest;
import com.example.sns.service.BadgeService;
import com.example.sns.service.ChatService;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 실패 응답은 GlobalExceptionHandler가 만든다.
 * 서비스가 던지는 예외의 종류가 곧 응답 코드라서, 여기서 다시 가로챌 필요가 없다.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/chats")
public class ChatController {
    private final ChatService chatService;
    private final BadgeService badgeService;

    /** 방 한 페이지에 불러올 메시지 수 */
    private static final int MESSAGE_PAGE_SIZE = 30;

    /** 내 채팅방 목록 */
    @GetMapping
    public ResponseEntity<?> getRooms(@AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(Map.of("rooms", chatService.getRooms(user.getUserId())));
    }

    /** 상대와의 방 열기 (없으면 생성) */
    @PostMapping("/with/{userId}")
    public ResponseEntity<?> openRoom(@PathVariable Long userId,
                                      @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(Map.of("roomId", chatService.openRoom(user.getUserId(), userId)));
    }

    /** 대화방 상단에 표시할 상대 */
    @GetMapping("/{roomId}")
    public ResponseEntity<?> getPartner(@PathVariable Long roomId,
                                        @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(chatService.getPartner(user.getUserId(), roomId));
    }

    /** 방의 메시지 한 묶음 (최신순). 이전 묶음은 화면 맨 위 메시지의 createdAt, id를 넘겨 받는다 */
    @GetMapping("/{roomId}/messages")
    public ResponseEntity<?> getMessages(@PathVariable Long roomId,
                                         @RequestParam(required = false)
                                         @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                                         @RequestParam(required = false) Long beforeId,
                                         @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(chatService.getMessages(user.getUserId(), roomId, beforeAt, beforeId, MESSAGE_PAGE_SIZE));
    }

    /** 메시지 전송 */
    @PostMapping("/{roomId}/messages")
    public ResponseEntity<?> sendMessage(@PathVariable Long roomId,
                                         @RequestBody ChatSendRequest request,
                                         @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(chatService.sendMessage(user.getUserId(), roomId, request.getContent()));
    }

    /** 메시지 수정 (상대가 읽기 전에만) */
    @PutMapping("/messages/{messageId}")
    public ResponseEntity<?> editMessage(@PathVariable Long messageId,
                                         @RequestBody ChatSendRequest request,
                                         @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(chatService.editMessage(user.getUserId(), messageId, request.getContent()));
    }

    /** 메시지 삭제 (상대가 읽기 전에만) */
    @DeleteMapping("/messages/{messageId}")
    public ResponseEntity<?> deleteMessage(@PathVariable Long messageId,
                                           @AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(chatService.deleteMessage(user.getUserId(), messageId));
    }

    /** 방에 들어왔을 때 읽음 처리 */
    @PostMapping("/{roomId}/read")
    public ResponseEntity<?> markAsRead(@PathVariable Long roomId,
                                        @AuthenticationPrincipal MyUserDetails user) {
        chatService.markAsRead(user.getUserId(), roomId);
        return ResponseEntity.ok(Map.of("success", true));
    }

    /**
     * 안 읽은 메시지 전체 수 (헤더 배지).
     * 페이지를 연 뒤, 대화방에서 읽음 처리한 뒤, 실시간 연결이 다시 이어졌을 때 부른다.
     */
    @GetMapping("/unread-count")
    public ResponseEntity<?> getUnreadCount(@AuthenticationPrincipal MyUserDetails user) {
        return ResponseEntity.ok(Map.of("count", badgeService.unreadChats(user.getUserId())));
    }
}
