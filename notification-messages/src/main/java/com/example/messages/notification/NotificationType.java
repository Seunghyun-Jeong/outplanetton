package com.example.messages.notification;

public enum NotificationType {
    FOLLOW(true),      // 나를 팔로우함
    POST_LIKE(true),   // 내 게시글에 좋아요를 누름
    COMMENT(false),    // 내 게시글에 댓글을 씀
    MENTION(false);    // 댓글에서 나를 언급했거나 내 댓글에 답글을 달았음

    private final boolean cancellable;

    NotificationType(boolean cancellable) {
        this.cancellable = cancellable;
    }

    /**
     * 껐다 켤 수 있어서 취소 이벤트가 있는 종류인지. 팔로우와 좋아요가 그렇다.
     *
     * 이 종류는 같은 알림을 다시 만들지 않고(그대로 두면 껐다 켤 때마다 알림이 쌓인다),
     * 순서가 바뀌어 온 이벤트가 마지막 상태를 뒤집지 않게 키별 마지막 반영 시각을 본다.
     * 댓글과 멘션은 같은 사람이 같은 게시글에 몇 번이든 남길 수 있고 매번 알려야 한다.
     *
     * 예전에는 "댓글만 빼고 전부 중복 제거"로 적혀 있었다. 그러면 새 종류가 생길 때마다
     * 아무도 정하지 않았는데 중복 제거 쪽으로 들어가버려서, 실제로 멘션을 추가할 때
     * 두번째 멘션 알림이 사라질 뻔했다. 그래서 어느 쪽인지를 여기에 적어두는 방식으로 바꿨다.
     */
    public boolean isCancellable() {
        return cancellable;
    }
}
