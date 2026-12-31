package com.example.sns.service;

import com.example.sns.dto.CommentDto;
import com.example.sns.dto.CommentPageDto;
import com.example.sns.dto.FeedCursor;
import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.MentionDto;
import com.example.sns.dto.PostDetailDto;
import com.example.sns.dto.PostResponse;
import com.example.sns.dto.PostSummaryDto;
import com.example.sns.dto.PostUpdateRequest;
import com.example.sns.dto.SearchResultDto;
import com.example.sns.entity.Comment;
import com.example.sns.entity.Post;
import com.example.sns.entity.PostBookmark;
import com.example.sns.entity.User;
import com.example.sns.exception.RecommendStoreUnavailableException;
import com.example.messages.notification.NotificationEvent;
import com.example.messages.notification.NotificationEvent.DeletedTarget;
import com.example.messages.web.ForbiddenException;
import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.sns.repository.CommentLikeRepository;
import com.example.sns.repository.CommentRepository;
import com.example.sns.repository.PostBookmarkRepository;
import com.example.sns.repository.PostLikeRepository;
import com.example.sns.repository.PostRepository;
import com.example.sns.repository.UserRepository;
import com.example.messages.web.TextContent;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PostService {
    private static final Logger log = LoggerFactory.getLogger(PostService.class);

    /** 피드에서 한 번에 불러오는 게시글 수 */
    private static final int FEED_PAGE_SIZE = 10;

    /** 프로필과 검색 탭에서 한 번에 불러오는 게시글 수. 한 줄에 3장씩 놓이므로 4줄이 꽉 차게 한다 */
    private static final int PROFILE_PAGE_SIZE = 12;

    /** 게시글 상세에서 댓글을 한 번에 불러오는 개수 (원 댓글, 답글 모두) */
    private static final int COMMENT_PAGE_SIZE = 20;

    private final PostRepository postRepository;
    private final UserRepository userRepository;
    private final PostLikeRepository postLikeRepository;
    private final CommentLikeRepository commentLikeRepository;
    private final CommentRepository commentRepository;
    private final FileStorageService fileStorageService;
    private final HashtagService hashtagService;
    private final MentionService mentionService;
    private final LatestFeedPost latestFeedPost;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final PhotoUrls photoUrls;
    private final RecommendationService recommendationService;
    private final SearchService searchService;
    private final PhotoDeletionService photoDeletionService;
    private final UserBlockService userBlockService;
    private final PostBookmarkRepository postBookmarkRepository;
    private final FollowingPosts followingPosts;

    public PostService(PostRepository postRepository, UserRepository userRepository, PostLikeRepository postLikeRepository, CommentLikeRepository commentLikeRepository, CommentRepository commentRepository, FileStorageService fileStorageService, HashtagService hashtagService, MentionService mentionService, LatestFeedPost latestFeedPost, ApplicationEventPublisher eventPublisher, TransactionTemplate transactionTemplate, PhotoUrls photoUrls, RecommendationService recommendationService, SearchService searchService, PhotoDeletionService photoDeletionService, UserBlockService userBlockService, PostBookmarkRepository postBookmarkRepository, FollowingPosts followingPosts) {
        this.postRepository = postRepository;
        this.userRepository = userRepository;
        this.postLikeRepository = postLikeRepository;
        this.commentLikeRepository = commentLikeRepository;
        this.commentRepository = commentRepository;
        this.fileStorageService = fileStorageService;
        this.hashtagService = hashtagService;
        this.mentionService = mentionService;
        this.latestFeedPost = latestFeedPost;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.photoUrls = photoUrls;
        this.recommendationService = recommendationService;
        this.searchService = searchService;
        this.photoDeletionService = photoDeletionService;
        this.userBlockService = userBlockService;
        this.postBookmarkRepository = postBookmarkRepository;
        this.followingPosts = followingPosts;
    }

    /**
     * 사진을 먼저 올리고 그 뒤에 트랜잭션을 연다. 저장소가 느려도 DB 커넥션을 점유한 채 기다리지 않아야 하고,
     * 커넥션은 첫 조회 뒤 요청 끝까지 잡힐 수 있어(OSIV) 올리기 전에는 DB를 조회하지 않는다.
     * 그래서 사용자 이름이 아니라 id를 받는다.
     */
    public PostResponse createPost(String content, MultipartFile image, Long userId) {
        if (image == null || image.isEmpty()) {
            throw new IllegalArgumentException("사진을 선택해주세요.");
        }
        String text = TextContent.require(content, Post.MAX_CONTENT_LENGTH);

        // 올린 뒤 DB 저장이 실패하면 글 없는 사진이 남는다. 화면에 보이지 않아 따로 지우지 않는다
        String imageUrl = fileStorageService.storePostImage(image, "post_" + userId);

        return transactionTemplate.execute(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new NotFoundException("유저를 찾을 수 없습니다."));

            Post post = new Post();
            post.setContent(text);
            post.setImageUrl(imageUrl);
            post.setAuthor(user);

            Post saved = postRepository.save(post);
            hashtagService.syncTags(saved);   // 본문의 #태그를 뽑아 연결
            latestFeedPost.evict();            // 새 글 확인이 기억해 둔 옛 값으로 답하지 않게
            return new PostResponse(saved.getId(), saved.getContent(), photoUrls.of(saved.getImageUrl()), user.getUsername(), saved.getCreatedAt());
        });
    }

    /** 키셋으로 읽는 피드 한 페이지. 홈과 검색 탭의 첫 페이지도 이 메서드로 받는다 */
    public FeedPageDto getFeed(FeedQuery query, LocalDateTime beforeAt, Long beforeId) {
        return getFeed(query, beforeAt, beforeId, null, 0);
    }

    /**
     * 피드 한 페이지. beforeAt, beforeId가 없으면 첫 페이지이고,
     * 있으면 그 글보다 먼저 쓴 글부터 이어서 준다.
     * 로그인한 홈과 검색어 없는 검색 탭은 저장해 둔 목록(listId)의 position부터 읽는다. 목록을 다룰 Redis가 멈추면
     * 전체 최신순으로 대신하고, 그 뒤의 다음 페이지 요청에는 beforeAt이 오므로 Redis를 보지 않는다.
     */
    public FeedPageDto getFeed(FeedQuery query, LocalDateTime beforeAt, Long beforeId, String listId, int position) {
        LocalDateTime now = LocalDateTime.now();
        // 프로필과 검색 탭은 사진을 작게 늘어놓으므로 썸네일을 보낸다
        boolean grid = query.kind() == FeedQuery.Kind.AUTHOR || query.kind() == FeedQuery.Kind.SEARCH;
        int size = grid ? PROFILE_PAGE_SIZE : FEED_PAGE_SIZE;
        boolean home = query.kind() == FeedQuery.Kind.ALL && query.userId() != null;
        boolean recommend = query.kind() == FeedQuery.Kind.SEARCH && query.q() == null;
        if ((home || recommend) && beforeAt == null) {
            try {
                RecommendationService.Page saved = home
                        ? recommendationService.homePage(query.userId(), listId, position, size)
                        : recommendationService.searchPage(query.userId(), listId, position, size);
                return new FeedPageDto(toSummaryDtos(findVisibleInOrder(saved.postIds(), query.userId(), now), query.userId(), grid),
                        saved.next());
            } catch (RecommendStoreUnavailableException e) {
                log.warn("글 목록 Redis를 쓰지 못해 최신순 피드로 대신한다: {}", e.getCause().toString());
            }
        }
        // 팔로잉 피드는 두 쿼리를 합친 목록이라 Slice가 아니다
        if (query.kind() == FeedQuery.Kind.FOLLOWING) {
            return followingFeed(query.userId(), now, beforeAt, beforeId, size);
        }
        PageRequest page = PageRequest.of(0, size);
        Slice<Post> slice = switch (query.kind()) {
            case ALL -> findLatest(query.userId(), now, beforeAt, beforeId, page);
            case SEARCH -> query.q() == null
                    ? findLatest(query.userId(), now, beforeAt, beforeId, page)
                    : findTagged(searchService.searchHashtags(query.q()).stream()
                            .map(SearchResultDto.HashtagResult::getName).toList(),
                            query.userId(), now, beforeAt, beforeId, page);
            case FOLLOWING -> throw new IllegalStateException("팔로잉 피드는 위에서 처리한다");
            case TAG -> findTagged(List.of(query.tag()), query.userId(), now, beforeAt, beforeId, page);
            case AUTHOR -> beforeAt == null
                    ? postRepository.findAuthorFeed(query.authorId(), query.userId(), now, page)
                    : postRepository.findAuthorFeedBefore(query.authorId(), query.userId(), now, beforeAt, beforeId,
                            page);
        };
        return new FeedPageDto(toSummaryDtos(slice.getContent(), query.userId(), grid), nextCursor(slice));
    }

    /** 내가 저장한 글 한 페이지. 커서는 글이 아니라 저장 기록의 (저장한 시각, id)다 */
    public FeedPageDto getBookmarks(Long userId, LocalDateTime beforeSavedAt, Long beforeBookmarkId) {
        LocalDateTime now = LocalDateTime.now();
        PageRequest page = PageRequest.of(0, PROFILE_PAGE_SIZE);
        Slice<PostBookmark> slice = beforeSavedAt == null
                ? postBookmarkRepository.findSaved(userId, now, page)
                : postBookmarkRepository.findSavedBefore(userId, now, beforeSavedAt, beforeBookmarkId, page);
        List<Post> posts = slice.getContent().stream().map(PostBookmark::getPost).toList();
        String next = null;
        if (slice.hasNext()) {
            PostBookmark last = slice.getContent().get(slice.getNumberOfElements() - 1);
            next = "beforeSavedAt=" + last.getSavedAt() + "&beforeBookmarkId=" + last.getId();
        }
        return new FeedPageDto(toSummaryDtos(posts, userId, true), next);
    }

    private Slice<Post> findLatest(Long viewerId, LocalDateTime now, LocalDateTime beforeAt, Long beforeId,
                                   PageRequest page) {
        return beforeAt == null
                ? postRepository.findFeed(viewerId, now, page)
                : postRepository.findFeedBefore(viewerId, now, beforeAt, beforeId, page);
    }

    private Slice<Post> findTagged(List<String> tags, Long viewerId, LocalDateTime now, LocalDateTime beforeAt,
                                   Long beforeId, PageRequest page) {
        if (tags.isEmpty()) {
            return new SliceImpl<>(List.of());
        }
        return beforeAt == null
                ? postRepository.findFeedByTags(tags, viewerId, now, page)
                : postRepository.findFeedByTagsBefore(tags, viewerId, now, beforeAt, beforeId, page);
    }

    /** 내가 팔로우한 사람들의 글과 내 글. 팔로우한 사람이 없으면 내 글만 나온다 */
    private FeedPageDto followingFeed(Long userId, LocalDateTime now, LocalDateTime beforeAt, Long beforeId,
                                      int size) {
        // 다음 페이지가 있는지 알기 위해 하나 더 읽는다
        List<FeedCursor> found = beforeAt == null
                ? followingPosts.latest(userId, now, size + 1)
                : followingPosts.before(userId, now, beforeAt, beforeId, size + 1);
        List<FeedCursor> current = found.subList(0, Math.min(size, found.size()));
        // 커서는 글을 다시 읽기 전 목록에서 만든다. 그 사이 글이 삭제돼도 다음 페이지 판단이 틀리지 않는다
        String next = found.size() > size ? beforeCursor(current.get(size - 1).createdAt(), current.get(size - 1).id())
                : null;
        List<Post> posts = findVisibleInOrder(current.stream().map(FeedCursor::id).toList(), userId, now);
        return new FeedPageDto(toSummaryDtos(posts, userId, false), next);
    }

    private String nextCursor(Slice<Post> slice) {
        if (!slice.hasNext()) {
            return null;
        }
        Post last = slice.getContent().get(slice.getNumberOfElements() - 1);
        return beforeCursor(last.getCreatedAt(), last.getId());
    }

    private String beforeCursor(LocalDateTime createdAt, Long id) {
        return "beforeAt=" + createdAt + "&beforeId=" + id;
    }

    /** id 목록의 순서대로 읽는다. 목록을 만든 뒤 삭제됐거나 작성자가 정지, 차단된 글은 빠진다 */
    private List<Post> findVisibleInOrder(List<Long> postIds, Long viewerId, LocalDateTime now) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Post> posts = postRepository.findVisibleByIds(postIds, viewerId, now).stream()
                .collect(Collectors.toMap(Post::getId, Function.identity()));
        return postIds.stream().map(posts::get).filter(Objects::nonNull).toList();
    }

    /**
     * 화면 맨 위 글(afterAt, afterId)보다 나중에 쓴 글이 이 피드에 있는지.
     * 화면이 비어 있으면(afterAt 없음) 보여줄 글이 하나라도 있는지를 본다.
     * 비로그인 홈은 누구에게나 답이 같아서 가장 최근 글을 잠깐 기억해 두고 비교만 한다.
     * 로그인한 홈은 팔로잉 글이 있으면 첫 카드가 가장 새 팔로잉 글이라 팔로잉 피드와 같은 기준이다.
     */
    public boolean hasNewPosts(FeedQuery query, LocalDateTime afterAt, Long afterId) {
        LocalDateTime now = LocalDateTime.now();
        return switch (query.kind()) {
            case ALL -> {
                if (query.userId() != null) {
                    yield followingPosts.hasNewer(query.userId(), now, afterAt, afterId);
                }
                FeedCursor latest = latestFeedPost.get(this::loadLatestFeedPost);
                yield latest != null && latest.isAfter(afterAt, afterId);
            }
            case FOLLOWING -> followingPosts.hasNewer(query.userId(), now, afterAt, afterId);
            case TAG -> afterAt == null
                    ? postRepository.findFeedByTags(List.of(query.tag()), query.userId(), now, onePost()).hasContent()
                    : !postRepository.findFeedByTagAfter(List.of(query.tag()), query.userId(), now, afterAt, afterId,
                            onePost()).isEmpty();
            // 검색 탭은 새 글 확인을 하지 않는다
            case SEARCH -> false;
            // 새 글 확인은 메인 피드에만 있다. 프로필 조건으로 묻는 경로는 없다
            case AUTHOR -> throw new IllegalArgumentException("프로필은 새 글 확인을 하지 않습니다.");
        };
    }

    private FeedCursor loadLatestFeedPost() {
        // 누구에게나 같은 값을 기억해 두므로 보는 사람 없이 읽는다
        return postRepository.findFeed(null, LocalDateTime.now(), onePost()).getContent().stream()
                .findFirst()
                .map(post -> new FeedCursor(post.getCreatedAt(), post.getId()))
                .orElse(null);
    }

    private PageRequest onePost() {
        return PageRequest.of(0, 1);
    }

    /**
     * 게시글 목록을 DTO로 변환한다.
     * 게시글마다 좋아요 수, 댓글 수, 좋아요 여부, 저장 여부를 따로 조회하면 N+1이 되므로,
     * 네 가지를 각각 한 번의 쿼리로 모아서 가져온 뒤 메모리에서 붙인다.
     */
    private List<PostSummaryDto> toSummaryDtos(List<Post> posts, Long currentUserId, boolean thumbnail) {
        if (posts.isEmpty()) {
            return List.of();
        }

        List<Long> postIds = posts.stream().map(Post::getId).collect(Collectors.toList());

        Map<Long, Long> likeCounts = toCountMap(postLikeRepository.countByPostIds(postIds));
        Map<Long, Long> commentCounts = toCountMap(commentRepository.countByPostIds(postIds));
        Set<Long> likedPostIds = currentUserId == null
                ? Set.of()
                : new HashSet<>(postLikeRepository.findLikedPostIds(currentUserId, postIds));
        Set<Long> bookmarkedPostIds = currentUserId == null
                ? Set.of()
                : new HashSet<>(postBookmarkRepository.findBookmarkedPostIds(currentUserId, postIds));

        return posts.stream()
                .map(post -> new PostSummaryDto(
                        post.getId(),
                        post.getAuthor().getUsername(),
                        post.getAuthor().getId(),
                        post.getCreatedAt().toString(),
                        post.getUpdatedAt() != null ? post.getUpdatedAt().toString() : null,
                        post.getContent(),
                        thumbnail ? photoUrls.thumbnail(post.getImageUrl()) : photoUrls.of(post.getImageUrl()),
                        photoUrls.gif(post.getImageUrl()) != null,
                        likeCounts.getOrDefault(post.getId(), 0L),
                        commentCounts.getOrDefault(post.getId(), 0L).intValue(),
                        likedPostIds.contains(post.getId()),
                        bookmarkedPostIds.contains(post.getId()),
                        post.getAuthor().isSuspended()
                ))
                .collect(Collectors.toList());
    }

    /** [postId, count] 결과를 Map으로 변환 */
    private Map<Long, Long> toCountMap(List<Object[]> rows) {
        Map<Long, Long> map = new HashMap<>();
        for (Object[] row : rows) {
            map.put((Long) row[0], (Long) row[1]);
        }
        return map;
    }

    public PostDetailDto getPostDetail(Long postId, Long currentUserId) {
        Post post = visible(postRepository.findByIdWithAuthor(postId), currentUserId);

        long likeCount = postLikeRepository.countByPost(post);

        final User currentUser = currentUserId != null ? userRepository.findById(currentUserId).orElse(null) : null;

        // 댓글은 전부 읽지 않고 원 댓글 첫 묶음만 담는다. 나머지는 스크롤하면서 getRootComments로 이어 받는다
        CommentPageDto firstComments = rootComments(postId, currentUserId, null, null);

        boolean postLikedByCurrentUser = false;
        if (currentUser != null) {
            postLikedByCurrentUser = postLikeRepository.existsByPostAndUser(post, currentUser);
        }

        boolean postAuthorSuspended = post.getAuthor().isSuspended();

        return new PostDetailDto(
                post.getId(),
                postAuthorSuspended ? null : post.getContent(),
                postAuthorSuspended ? null : photoUrls.of(post.getImageUrl()),
                postAuthorSuspended ? null : photoUrls.gif(post.getImageUrl()),
                postAuthorSuspended ? null : post.getAuthor().getUsername(),
                postAuthorSuspended ? null : post.getAuthor().getId(),
                postAuthorSuspended ? null : photoUrls.of(post.getAuthor().getProfileImageUrl()),
                post.getCreatedAt().toString(),
                post.getUpdatedAt() != null ? post.getUpdatedAt().toString() : null,
                likeCount,
                commentRepository.countByPostId(postId),   // 답글도 댓글 수에 포함한다
                firstComments.getComments(),
                firstComments.isHasNext(),
                postLikedByCurrentUser,
                currentUserId != null && postBookmarkRepository.existsByUser_IdAndPost_Id(currentUserId, postId),
                postAuthorSuspended
        );
    }

    /**
     * 원 댓글 한 묶음 (최신순). beforeAt, beforeId가 없으면 첫 묶음이고,
     * 있으면 그 댓글보다 먼저 쓴 것부터 이어서 준다.
     */
    public CommentPageDto getRootComments(Long postId, Long currentUserId, LocalDateTime beforeAt, Long beforeId) {
        requireVisiblePost(postId, currentUserId);
        return rootComments(postId, currentUserId, beforeAt, beforeId);
    }

    private CommentPageDto rootComments(Long postId, Long currentUserId, LocalDateTime beforeAt, Long beforeId) {
        Slice<Comment> slice = beforeAt == null
                ? commentRepository.findRootComments(postId, currentUserId, commentPage())
                : commentRepository.findRootCommentsBefore(postId, currentUserId, beforeAt, beforeId, commentPage());
        return new CommentPageDto(toCommentDtos(slice.getContent(), currentUserId), slice.hasNext());
    }

    /**
     * 한 원 댓글의 답글 한 묶음 (오래된 순). afterAt, afterId가 없으면 첫 묶음이고,
     * 있으면 그 답글보다 나중에 쓴 것부터 이어서 준다.
     */
    public CommentPageDto getReplies(Long postId, Long parentId, Long currentUserId,
                                     LocalDateTime afterAt, Long afterId) {
        requireVisiblePost(postId, currentUserId);
        // 원 댓글이 안 보이면 그 답글도 안 보인다. 없는 원 댓글처럼 빈 목록을 준다
        if (currentUserId != null && commentRepository.findById(parentId)
                .filter(parent -> userBlockService.hidesComment(currentUserId, parent))
                .isPresent()) {
            return new CommentPageDto(List.of(), false);
        }
        Slice<Comment> slice = afterAt == null
                ? commentRepository.findReplies(postId, parentId, currentUserId, commentPage())
                : commentRepository.findRepliesAfter(postId, parentId, currentUserId, afterAt, afterId,
                        commentPage());
        return new CommentPageDto(toCommentDtos(slice.getContent(), currentUserId), slice.hasNext());
    }

    /** 댓글 하나. 방금 쓴 댓글을 모달을 다시 열지 않고 목록에 붙일 때 쓴다 */
    public CommentDto getComment(Long postId, Long commentId, Long currentUserId) {
        Comment comment = commentRepository.findById(commentId)
                .filter(c -> c.getPost().getId().equals(postId)
                        && !userBlockService.hidesComment(currentUserId, c))
                .orElseThrow(() -> new NotFoundException("댓글을 찾을 수 없습니다."));
        return toCommentDtos(List.of(comment), currentUserId).get(0);
    }

    private void requireVisiblePost(Long postId, Long viewerId) {
        visible(postRepository.findById(postId), viewerId);
    }

    private Post visible(Optional<Post> found, Long viewerId) {
        Post post = found.orElseThrow(PostRepository::notFound);
        userBlockService.requireVisible(viewerId, post);
        return post;
    }

    private PageRequest commentPage() {
        return PageRequest.of(0, COMMENT_PAGE_SIZE);
    }

    /**
     * 댓글 묶음을 화면에 줄 형태로 바꾼다.
     *
     * 좋아요 수, 내가 눌렀는지 여부, 답글 수, 멘션 대상은 댓글마다 조회하지 않고 묶음의 id로 한 번씩만 조회한다.
     * 예전에 피드에서 게시글마다 조회하다가 쿼리가 59번 나갔던 것과 같은 모양이 되지 않게 하기 위해서다.
     */
    private List<CommentDto> toCommentDtos(List<Comment> comments, Long currentUserId) {
        if (comments.isEmpty()) {
            return List.of();
        }

        List<Long> commentIds = comments.stream().map(Comment::getId).toList();
        Map<Long, Long> likeCounts = toCountMap(commentLikeRepository.countByCommentIds(commentIds));
        Set<Long> likedByMe = currentUserId == null
                ? Set.of()
                : new HashSet<>(commentLikeRepository.findLikedCommentIds(currentUserId, commentIds));

        // 답글 수는 원 댓글에만 있다. 답글 묶음이면 조회하지 않는다
        List<Long> rootIds = comments.stream().filter(c -> !c.isReply()).map(Comment::getId).toList();
        Map<Long, Long> replyCounts = rootIds.isEmpty()
                ? Map.of()
                : toCountMap(commentRepository.countRepliesByParentIds(rootIds, currentUserId));

        // 멘션도 댓글마다 조회하면 같은 문제가 반복되므로, 모든 댓글의 @아이디를 모아 한 번에 찾는다
        Map<String, MentionDto> mentionsByName = resolveMentions(comments, currentUserId);

        return comments.stream()
                .map(comment -> toCommentDto(comment, likeCounts, likedByMe, replyCounts, mentionsByName))
                .toList();
    }

    /**
     * 댓글 전체에 적힌 @아이디를 한 번에 조회해 아이디로 찾을 수 있게 만든다.
     * 보는 사람과 차단 관계인 사람은 빼서 링크 없이 글자로 남긴다.
     */
    private Map<String, MentionDto> resolveMentions(List<Comment> comments, Long viewerId) {
        Set<String> names = new HashSet<>();
        for (Comment comment : comments) {
            if (!comment.getAuthor().isSuspended()) {
                names.addAll(mentionService.extractUsernames(comment.getContent()));
            }
        }
        if (names.isEmpty()) {
            return Map.of();
        }

        List<User> users = mentionService.findByUsernames(names);
        Set<Long> blocked = userBlockService.blockedAmong(viewerId, users.stream().map(User::getId).toList());
        return users.stream()
                .filter(user -> !blocked.contains(user.getId()))
                .collect(Collectors.toMap(
                        User::getUsername,
                        user -> new MentionDto(user.getUsername(), user.getId())));
    }

    private CommentDto toCommentDto(Comment comment, Map<Long, Long> likeCounts, Set<Long> likedByMe,
                                    Map<Long, Long> replyCounts, Map<String, MentionDto> mentionsByName) {
        boolean suspended = comment.getAuthor().isSuspended();

        CommentDto dto = new CommentDto();
        dto.setId(comment.getId());
        dto.setAuthor(suspended ? null : comment.getAuthor().getUsername());
        dto.setAuthorId(suspended ? null : comment.getAuthor().getId());
        dto.setAuthorProfileImageUrl(suspended ? null : photoUrls.of(comment.getAuthor().getProfileImageUrl()));
        dto.setContent(suspended ? null : comment.getContent());
        dto.setCreatedAt(comment.getCreatedAt().toString());
        dto.setUpdatedAt(comment.getUpdatedAt() != null ? comment.getUpdatedAt().toString() : null);
        dto.setLikeCount(likeCounts.getOrDefault(comment.getId(), 0L));
        dto.setLikedByCurrentUser(likedByMe.contains(comment.getId()));
        dto.setSuspended(suspended);
        dto.setParentId(comment.isReply() ? comment.getParent().getId() : null);
        dto.setReplyCount(replyCounts.getOrDefault(comment.getId(), 0L));

        // 정지된 사람의 댓글은 내용을 가리므로 멘션도 내려주지 않는다.
        // 없는 아이디를 적었으면 여기서 걸러져 링크가 생기지 않는다.
        if (!suspended) {
            dto.setMentions(mentionService.extractUsernames(comment.getContent()).stream()
                    .map(mentionsByName::get)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList()));
        }
        return dto;
    }

    @Transactional
    public void deletePost(Long postId, String username, String role) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new NotFoundException("게시글을 찾을 수 없습니다."));

        if (!post.getAuthor().getUsername().equals(username) && !"ADMIN".equals(role)) {
            throw new ForbiddenException("게시글 삭제 권한이 없습니다.");
        }

        photoDeletionService.schedule(post.getImageUrl());
        postRepository.delete(post);
        // 댓글과 멘션 알림에도 postId가 있어서 댓글마다 보내지 않는다
        eventPublisher.publishEvent(NotificationEvent.targetDeleted(DeletedTarget.Kind.POST, postId));
    }

    @Transactional
    public void updatePost(Long postId, PostUpdateRequest request, String username) {
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new NotFoundException("게시글을 찾을 수 없습니다."));

        if (!post.getAuthor().getUsername().equals(username)) {
            throw new ForbiddenException("게시글 수정 권한이 없습니다.");
        }

        post.setContent(TextContent.require(request.getContent(), Post.MAX_CONTENT_LENGTH));
        post.setUpdatedAt(LocalDateTime.now());
        hashtagService.syncTags(post);   // 본문이 바뀌었으니 태그도 다시 계산
    }

    /** 프로필의 게시물 수 */
    public long countPosts(Long userId) {
        return postRepository.countByAuthor_Id(userId);
    }

    /** 한 사람의 글 전부. 관리자 화면(사용자별 작성 글)만 쓴다. 프로필은 getFeed로 끊어 읽는다 */
    public List<PostSummaryDto> getPostsByUserIdWithExtras(Long userId, Long currentUserId) {
        return toSummaryDtos(postRepository.findByAuthorIdWithAuthor(userId), currentUserId, false);
    }
}