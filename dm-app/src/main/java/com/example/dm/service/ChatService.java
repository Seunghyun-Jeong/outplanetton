package com.example.dm.service;

import com.example.dm.dto.ChatMessageDto;
import com.example.dm.dto.ChatMessagePageDto;
import com.example.dm.dto.ChatPartnerDto;
import com.example.dm.dto.ChatRoomDto;
import com.example.dm.entity.ChatMessage;
import com.example.dm.entity.ChatRoom;
import com.example.dm.entity.DmMember;
import com.example.messages.web.ForbiddenException;
import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.messages.dm.DmLimits;
import com.example.messages.push.PushPublisher;
import com.example.dm.repository.ChatMessageRepository;
import com.example.dm.repository.ChatRoomRepository;
import com.example.dm.repository.DmMemberRepository;
import com.example.messages.web.TextContent;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 상대 회원은 DM 회원 사본(DmMember)만 읽는다. 회원 테이블은 본 앱의 스키마에 있다 */
@Service
@RequiredArgsConstructor
public class ChatService {
    private static final String MEMBER_NOT_FOUND = "유저를 찾을 수 없습니다. 방금 가입한 유저라면 잠시 후 다시 시도해 주세요.";

    private static final String SEND_DENIED = "메시지를 보낼 수 없는 상대입니다.";

    private static final String ALREADY_READ = "상대가 읽은 메시지는 수정하거나 삭제할 수 없습니다.";

    private final ChatRoomRepository chatRoomRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final DmMemberRepository dmMemberRepository;
    private final DmBlockService dmBlockService;
    private final PushPublisher pushPublisher;
    private final PhotoUrls photoUrls;

    /**
     * 상대와의 방을 연다. 이미 있으면 그 방을, 없으면 새로 만들어 돌려준다.
     * 어느 쪽이 먼저 열어도 같은 방이 되도록 id가 작은 쪽을 user1로 저장한다.
     *
     * 트랜잭션으로 묶지 않는다. 묶으면 중복 저장이 실패할 때 트랜잭션 전체가 롤백 대상이 되고,
     * MySQL의 REPEATABLE READ에서는 다시 조회해도 다른 요청이 방금 만든 방을 못 볼 수 있다.
     */
    public Long openRoom(Long myId, Long partnerId) {
        if (myId.equals(partnerId)) {
            throw new IllegalArgumentException("자기 자신과는 대화할 수 없습니다.");
        }
        DmMember partner = findMember(partnerId);
        // 내가 차단한 상대는 없는 회원과 같이 답한다. 정지 안내보다 먼저 확인한다.
        // 상대가 나를 차단한 것은 드러나지 않게 평소처럼 연다
        if (dmBlockService.isBlocking(myId, partnerId)) {
            throw new NotFoundException(MEMBER_NOT_FOUND);
        }
        if (partner.isSuspended()) {
            throw new IllegalArgumentException("정지된 유저와는 대화할 수 없습니다.");
        }

        Long user1Id = Math.min(myId, partnerId);
        Long user2Id = Math.max(myId, partnerId);

        return chatRoomRepository.findByUser1IdAndUser2Id(user1Id, user2Id)
                .orElseGet(() -> createRoom(user1Id, user2Id))
                .getId();
    }

    /** 조회와 저장 사이에 다른 요청이 같은 방을 먼저 만들 수 있다. 그러면 유니크 제약에 걸리므로 그 방을 돌려준다 */
    private ChatRoom createRoom(Long user1Id, Long user2Id) {
        ChatRoom room = new ChatRoom();
        room.setUser1Id(user1Id);
        room.setUser2Id(user2Id);
        try {
            return chatRoomRepository.save(room);
        } catch (DataIntegrityViolationException e) {
            // 방이 없으면 다른 제약 위반이므로 숨기지 않는다
            return chatRoomRepository.findByUser1IdAndUser2Id(user1Id, user2Id)
                    .orElseThrow(() -> e);
        }
    }

    /** 내 채팅방 목록 (최근 대화 순, 마지막 메시지와 안읽은 수 포함) */
    public List<ChatRoomDto> getRooms(Long myId) {
        List<ChatRoom> rooms = chatRoomRepository.findAllByParticipant(myId);
        if (rooms.isEmpty()) {
            return List.of();
        }

        // 방마다 따로 조회하면 N+1이 되므로 마지막 메시지와 안읽은 수를 각각 한 번에 가져온다
        List<Long> roomIds = rooms.stream().map(ChatRoom::getId).collect(Collectors.toList());

        Map<Long, ChatMessage> lastMessages = chatMessageRepository.findLastMessages(roomIds).stream()
                .collect(Collectors.toMap(m -> m.getRoom().getId(), m -> m));
        // 마지막 메시지가 나에게 전달되지 않은 방만 모아, 보이는 마지막 메시지를 한 번에 다시 찾는다
        Set<Long> hiddenRoomIds = lastMessages.values().stream()
                .filter(m -> !m.isVisibleTo(myId))
                .map(m -> m.getRoom().getId())
                .collect(Collectors.toSet());
        if (!hiddenRoomIds.isEmpty()) {
            lastMessages.keySet().removeAll(hiddenRoomIds);
            for (ChatMessage m : chatMessageRepository.findLastVisibleMessages(hiddenRoomIds, myId)) {
                lastMessages.put(m.getRoom().getId(), m);
            }
        }

        Map<Long, Long> unreadCounts = new HashMap<>();
        for (Object[] row : chatMessageRepository.countUnreadByRoomIds(roomIds, myId)) {
            unreadCounts.put((Long) row[0], (Long) row[1]);
        }

        // 상대도 방마다 읽지 않고 한 번에 가져온다
        List<Long> partnerIds = rooms.stream().map(room -> room.getPartnerIdOf(myId)).toList();
        Map<Long, DmMember> partners = dmMemberRepository.findAllById(partnerIds).stream()
                .filter(member -> !member.isHidden())
                .collect(Collectors.toMap(DmMember::getId, member -> member));
        Set<Long> blockers = dmBlockService.blockersOf(myId, partnerIds);
        Set<Long> blocked = dmBlockService.blockedBy(myId, partnerIds);

        Function<ChatRoom, LocalDateTime> shownAt = room -> {
            ChatMessage last = lastMessages.get(room.getId());
            return last != null ? last.getCreatedAt() : room.getLastMessageAt();
        };

        return rooms.stream()
                // 상대가 탈퇴 유예 중이거나, 탈퇴 반영과 방 열기가 동시에 일어나 상대가 없는 방이 남은 경우
                .filter(room -> partners.containsKey(room.getPartnerIdOf(myId)))
                // 차단당한 상대가 열었거나 막힌 메시지만 보낸 방은 보이지 않는다
                .filter(room -> lastMessages.containsKey(room.getId())
                        || !hiddenRoomIds.contains(room.getId()) && !blocked.contains(room.getPartnerIdOf(myId)))
                .sorted(Comparator.comparing(shownAt).thenComparing(ChatRoom::getId).reversed())
                .map(room -> {
                    DmMember partner = partners.get(room.getPartnerIdOf(myId));
                    ChatMessage last = lastMessages.get(room.getId());
                    return new ChatRoomDto(
                            room.getId(),
                            partner.getId(),
                            partner.getUsername(),
                            photoOf(partner, blockers.contains(partner.getId())),
                            last != null ? last.getContent() : null,
                            last != null && last.isDeleted(),
                            shownAt.apply(room).toString(),
                            unreadCounts.getOrDefault(room.getId(), 0L)
                    );
                })
                .collect(Collectors.toList());
    }

    /** 헤더 배지용. 상대가 보냈고 내가 아직 안 읽은 메시지 수 */
    public long countUnread(Long myId) {
        return chatMessageRepository.countTotalUnread(myId);
    }

    /** 대화방 상단에 표시할 상대. 참여자만 볼 수 있다 */
    public ChatPartnerDto getPartner(Long myId, Long roomId) {
        DmMember partner = findMember(findRoomOf(myId, roomId).getPartnerIdOf(myId));
        return new ChatPartnerDto(partner.getId(), partner.getUsername(),
                photoOf(partner, dmBlockService.isBlocking(partner.getId(), myId)));
    }

    /**
     * 방의 메시지 한 묶음 (최신순). 참여자만 볼 수 있다.
     * beforeAt, beforeId가 없으면 최신 묶음이고, 있으면 그 메시지보다 먼저 보낸 것부터 준다.
     */
    public ChatMessagePageDto getMessages(Long myId, Long roomId, LocalDateTime beforeAt, Long beforeId, int size) {
        ChatRoom room = findRoomOf(myId, roomId);
        findMember(room.getPartnerIdOf(myId));

        Slice<ChatMessage> slice = beforeAt == null
                ? chatMessageRepository.findLatest(room, myId, PageRequest.of(0, size))
                : chatMessageRepository.findByRoomBefore(room, myId, beforeAt, beforeId, PageRequest.of(0, size));

        List<ChatMessageDto> messages = slice.getContent().stream()
                .map(this::toDto)
                .collect(Collectors.toList());

        return new ChatMessagePageDto(messages, slice.hasNext());
    }

    /**
     * 메시지 전송. 참여자만 보낼 수 있고, 정지된 상대와 내가 차단한 상대에게는 보낼 수 없다.
     * 상대가 나를 차단했으면 드러나지 않게 성공으로 답하되, 저장만 하고 전달하지 않는다.
     */
    @Transactional
    public ChatMessageDto sendMessage(Long myId, Long roomId, String content) {
        String text = TextContent.require(content, DmLimits.MAX_CONTENT_LENGTH);

        ChatRoom room = findRoomOf(myId, roomId);
        Long partnerId = room.getPartnerIdOf(myId);
        requireNotBlocking(myId, partnerId);
        if (findMember(partnerId).isSuspended()) {
            throw new IllegalArgumentException("정지된 유저와는 대화할 수 없습니다.");
        }

        ChatMessage message = new ChatMessage();
        message.setRoom(room);
        message.setSenderId(myId);
        message.setContent(text);
        boolean undelivered = dmBlockService.isBlocking(partnerId, myId);
        message.setUndelivered(undelivered);
        message.setRead(undelivered);
        message.setReadHidden(undelivered);
        chatMessageRepository.save(message);

        ChatMessageDto dto = toDto(message);
        if (!undelivered) {
            room.setLastMessageAt(message.getCreatedAt());
            // 상대가 접속 중인 서버가 새 메시지와 갱신된 안읽음 수를 바로 밀어준다
            pushPublisher.content(partnerId, Map.of("type", "chat-message", "message", dto));
            pushPublisher.chatBadge(partnerId);
        }

        return dto;
    }

    /**
     * 메시지 수정. 상대가 아직 읽지 않은 내 메시지만 가능하다.
     * 수정 후에는 상대 화면도 갱신되도록 푸시한다.
     */
    @Transactional
    public ChatMessageDto editMessage(Long myId, Long messageId, String content) {
        String text = TextContent.require(content, DmLimits.MAX_CONTENT_LENGTH);

        ChatMessage message = findModifiableMessage(myId, messageId);
        // 안 읽힌 옛 메시지를 고치면 새 내용을 보낼 수 있어 전송과 같이 막는다
        Long partnerId = message.getRoom().getPartnerIdOf(myId);
        requireNotBlocking(myId, partnerId);
        // 상대가 나를 차단한 것은 드러나지 않게 읽힌 메시지와 같이 답한다
        if (!message.isUndelivered() && dmBlockService.isBlocking(partnerId, myId)) {
            throw new IllegalArgumentException(ALREADY_READ);
        }
        message.setContent(text);
        message.setEdited(true);

        ChatMessageDto dto = toDto(message);
        pushToPartner(message, myId, dto);
        return dto;
    }

    /**
     * 메시지 삭제. 상대가 아직 읽지 않은 내 메시지만 가능하다.
     * 행은 남기고 표시만 바꾼다 — 그 자리에 "삭제된 메시지입니다"를 그려야 하기 때문이다.
     */
    @Transactional
    public ChatMessageDto deleteMessage(Long myId, Long messageId) {
        ChatMessage message = findModifiableMessage(myId, messageId);
        message.setContent("");   // 안 읽힌 내용이라 보관하지 않는다
        message.setDeleted(true);

        ChatMessageDto dto = toDto(message);
        pushToPartner(message, myId, dto);
        return dto;
    }

    private void requireNotBlocking(Long myId, Long partnerId) {
        if (dmBlockService.isBlocking(myId, partnerId)) {
            throw new ForbiddenException(SEND_DENIED);
        }
    }

    /**
     * 수정·삭제가 가능한 메시지인지 확인한다.
     * 두 기능이 같은 규칙을 쓰도록 한곳에 모았다.
     * 클라이언트가 메뉴를 숨기더라도, 메뉴가 떠 있는 사이 상대가 읽을 수 있으므로
     * 서버에서 읽음 여부를 최종 판단한다.
     */
    private ChatMessage findModifiableMessage(Long myId, Long messageId) {
        ChatMessage message = chatMessageRepository.findById(messageId)
                .orElseThrow(() -> new NotFoundException("메시지를 찾을 수 없습니다."));

        if (!message.getSenderId().equals(myId)) {
            throw new ForbiddenException("본인이 보낸 메시지만 수정하거나 삭제할 수 있습니다.");
        }
        // 탈퇴 유예 중인 상대에게는 전송처럼 수정과 삭제도 없는 회원으로 답한다
        findMember(message.getRoom().getPartnerIdOf(myId));
        if (message.isDeleted()) {
            throw new IllegalArgumentException("이미 삭제된 메시지입니다.");
        }
        // 전달되지 않은 메시지의 isRead는 안 읽은 수에서 빼려는 값이라 상대가 읽은 것이 아니다
        if (message.isRead() && !message.isUndelivered()) {
            throw new IllegalArgumentException(ALREADY_READ);
        }
        return message;
    }

    /** 수정·삭제 결과를 상대 화면에도 반영시킨다 */
    private void pushToPartner(ChatMessage message, Long myId, ChatMessageDto dto) {
        if (message.isUndelivered()) {
            return;
        }
        Long partnerId = message.getRoom().getPartnerIdOf(myId);
        pushPublisher.content(partnerId, Map.of("type", "chat-message-updated", "message", dto));
    }

    /** 방에 들어왔을 때 상대가 보낸 메시지를 읽음 처리 */
    @Transactional
    public void markAsRead(Long myId, Long roomId) {
        ChatRoom room = findRoomOf(myId, roomId);
        Long partnerId = room.getPartnerIdOf(myId);
        findMember(partnerId);
        List<Long> unreadIds = chatMessageRepository.findUnreadIds(room, myId);
        // 내가 차단한 상대에게는 읽었다는 것을 알리지 않는다. 해제한 뒤에도 읽음으로 바뀌지 않게 메시지에 남긴다
        boolean hidden = dmBlockService.isBlocking(myId, partnerId);
        int updated = unreadIds.isEmpty() ? 0 : chatMessageRepository.markAsRead(unreadIds, hidden);
        // 다른 탭에 떠 있는 내 배지도 함께 줄어들도록 밀어준다
        pushPublisher.chatBadge(myId);
        // 실제로 읽은 게 있으면, 보낸 사람 화면의 읽음 표시가 바로 켜지도록 알린다
        if (updated > 0 && !hidden) {
            pushPublisher.content(partnerId,
                    Map.of("type", "chat-read", "roomId", room.getId(), "messageIds", unreadIds));
        }
    }

    /**
     * 회원 탈퇴 이벤트를 반영할 때 참여한 방과 메시지를 지운다. 메시지가 많아도 DELETE는 두 번이다.
     * 벌크 DELETE라 호출한 쪽이 조회해 둔 엔티티를 떼어 내지 않게 영속성 컨텍스트는 비우지 않는다.
     */
    @Transactional
    public void deleteAllOf(Long userId) {
        chatMessageRepository.deleteAllByRoomParticipant(userId);
        chatRoomRepository.deleteAllByParticipant(userId);
    }

    /** 방을 찾고, 내가 참여자가 아니면 거부한다 */
    private ChatRoom findRoomOf(Long myId, Long roomId) {
        ChatRoom room = chatRoomRepository.findById(roomId)
                .orElseThrow(() -> new NotFoundException("채팅방을 찾을 수 없습니다."));
        if (!room.hasParticipant(myId)) {
            throw new ForbiddenException("참여 중인 채팅방이 아닙니다.");
        }
        return room;
    }

    private DmMember findMember(Long userId) {
        return dmMemberRepository.findById(userId)
                .filter(member -> !member.isHidden())
                .orElseThrow(() -> new NotFoundException(MEMBER_NOT_FOUND));
    }

    /** 나를 차단한 상대의 사진은 주지 않는다. 화면은 null이면 기본 이미지를 쓴다 */
    private String photoOf(DmMember partner, boolean blocksMe) {
        return blocksMe ? null : photoUrls.of(partner.getProfileImageUrl());
    }

    private ChatMessageDto toDto(ChatMessage m) {
        return new ChatMessageDto(
                m.getId(),
                m.getRoom().getId(),
                m.getSenderId(),
                m.getContent(),
                m.getCreatedAt().toString(),
                m.isRead() && !m.isReadHidden(),
                m.isEdited(),
                m.isDeleted()
        );
    }
}
