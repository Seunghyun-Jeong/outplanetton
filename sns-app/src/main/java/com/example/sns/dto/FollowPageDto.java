package com.example.sns.dto;

import com.example.messages.web.PhotoUrls;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.data.domain.Slice;

/** 팔로워 / 팔로잉 / 차단 목록 한 페이지 */
@Getter
@AllArgsConstructor
public class FollowPageDto {
    /** 목록을 한 번에 불러오는 사람 수 */
    public static final int PAGE_SIZE = 20;

    private List<FollowUserDto> users;
    private boolean hasNext;

    /** DB의 사진 경로를 화면에 줄 주소로 바꿔 담는다 */
    public static FollowPageDto of(Slice<FollowUserDto> slice, PhotoUrls photoUrls) {
        return new FollowPageDto(slice.getContent().stream()
                .map(user -> user.withProfileImageUrl(photoUrls.of(user.getProfileImageUrl())))
                .toList(), slice.hasNext());
    }
}
