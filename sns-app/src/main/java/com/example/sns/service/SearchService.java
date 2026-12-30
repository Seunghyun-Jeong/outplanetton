package com.example.sns.service;

import com.example.messages.web.PhotoUrls;
import com.example.sns.dto.SearchResultDto;
import com.example.sns.repository.HashtagRepository;
import com.example.sns.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SearchService {
    private final UserRepository userRepository;
    private final HashtagRepository hashtagRepository;
    private final PhotoUrls photoUrls;

    /** 각 영역에서 보여줄 최대 개수 */
    private static final int LIMIT = 8;

    /** viewerId는 비로그인이면 null */
    public SearchResultDto search(String keyword, Long viewerId) {
        String q = normalize(keyword);
        if (q.isBlank()) {
            return new SearchResultDto(List.of(), List.of());
        }

        List<SearchResultDto.UserResult> users =
                userRepository.searchByUsername(q, viewerId, LocalDateTime.now(), PageRequest.of(0, LIMIT)).stream()
                        .map(u -> new SearchResultDto.UserResult(u.getId(), u.getUsername(),
                                photoUrls.of(u.getProfileImageUrl())))
                        .collect(Collectors.toList());

        return new SearchResultDto(users, findHashtags(q));
    }

    /** 검색어와 맞는 해시태그. 검색 탭의 게시글도 화면에 보여 주는 해시태그와 같은 것을 써야 해서 같이 쓴다 */
    public List<SearchResultDto.HashtagResult> searchHashtags(String keyword) {
        String q = normalize(keyword);
        return q.isBlank() ? List.of() : findHashtags(q);
    }

    // 검색어 앞의 # 은 태그를 찾겠다는 뜻이므로 떼고 검색한다
    private String normalize(String keyword) {
        String q = keyword == null ? "" : keyword.trim();
        return q.startsWith("#") ? q.substring(1) : q;
    }

    private List<SearchResultDto.HashtagResult> findHashtags(String q) {
        return hashtagRepository.searchByKeyword(q, PageRequest.of(0, LIMIT)).stream()
                .map(row -> new SearchResultDto.HashtagResult((String) row[0], (Long) row[1]))
                .collect(Collectors.toList());
    }
}
