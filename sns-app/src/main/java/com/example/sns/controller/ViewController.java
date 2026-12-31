package com.example.sns.controller;

import com.example.messages.web.NotFoundException;
import com.example.sns.config.MyUserDetails;
import com.example.sns.dto.CommentPageDto;
import com.example.sns.dto.FeedPageDto;
import com.example.sns.dto.FeedQuery;
import com.example.sns.dto.PostDetailDto;
import com.example.sns.dto.ReportDetailDto;
import com.example.sns.dto.UserProfileDto;
import com.example.sns.entity.Report;
import com.example.sns.service.CommentService;
import com.example.sns.service.FollowService;
import com.example.sns.service.PostService;
import com.example.sns.service.ReportService;
import com.example.sns.service.UserBlockService;
import com.example.sns.service.UserService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * SSR 페이지 컨트롤러.
 * 인증 정보는 JwtAuthFilter가 세팅한 SecurityContext에서 받는다.
 * API(401 JSON)와 달리 페이지는 로그인 화면으로 리다이렉트해야 하므로 여기서 분기한다.
 */
@Controller
@RequiredArgsConstructor
public class ViewController {
    private final PostService postService;
    private final UserService userService;
    private final CommentService commentService;
    private final FollowService followService;
    private final ReportService reportService;
    private final UserBlockService userBlockService;

    /** 화면 컨트롤러는 REST 예외 처리를 거치지 않는다. 없는 대상과 차단당한 대상이 같은 404가 되게 한다 */
    @ExceptionHandler(NotFoundException.class)
    public void notFound(HttpServletResponse response) throws IOException {
        response.sendError(HttpStatus.NOT_FOUND.value());
    }

    @GetMapping("/signup")
    public String signupPage() {
        return "signup";
    }

    @GetMapping("/login")
    public String loginPage() {
        return "login";
    }

    @GetMapping("/password")
    public String passwordPage() {
        return "password";
    }

    @GetMapping("/post")
    public String postPage(@AuthenticationPrincipal MyUserDetails user) {
        if (user == null) {
            return "redirect:/login";
        }
        return "post";
    }

    @GetMapping("/")
    public String mainPage(Model model,
                           @RequestParam(value = "tab", required = false, defaultValue = "all") String tab,
                           @RequestParam(value = "tag", required = false) String tag,
                           @RequestParam(value = "q", required = false) String q,
                           @AuthenticationPrincipal MyUserDetails user) {
        addFeed(model, tab, tag, q, null, null, null, null, 0, user);
        return "main";
    }

    /**
     * 게시글 카드만 HTML 조각으로 반환.
     * 무한 스크롤의 다음 묶음과, 탭 전환 시 첫 묶음 교체에 같이 쓴다.
     * 탭 전환이 페이지 전체를 다시 불러오면 배경 별자리까지 새로 뽑히기 때문에 피드만 바꾼다.
     * 다음 페이지는 앞 응답의 next를 그대로 붙여 받는다(키셋 피드는 beforeAt과 beforeId, 저장한 목록은 list와 position).
     * 프로필은 author로 그 사람의 글을 받는다.
     */
    @GetMapping("/feed")
    public String feedPage(Model model,
                           @RequestParam(value = "tab", required = false, defaultValue = "all") String tab,
                           @RequestParam(value = "tag", required = false) String tag,
                           @RequestParam(value = "q", required = false) String q,
                           @RequestParam(value = "author", required = false) Long author,
                           @RequestParam(required = false)
                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                           @RequestParam(required = false) Long beforeId,
                           @RequestParam(required = false) String list,
                           @RequestParam(required = false, defaultValue = "0") int position,
                           @AuthenticationPrincipal MyUserDetails user) {
        // 화면 컨트롤러라 REST 예외 처리를 거치지 않으므로 상태 코드를 직접 정한다
        if (position < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        addFeed(model, tab, tag, q, author, beforeAt, beforeId, list, position, user);
        return "fragments/postCards :: cards";
    }

    /**
     * 탭과 태그로 고른 피드를 모델에 담는다.
     * 첫 화면과 이어 받는 페이지가 같은 규칙으로 골라야 해서 한 곳에 두고, 고르는 규칙은 FeedQuery가 정한다.
     */
    private void addFeed(Model model, String tab, String tag, String q, Long author, LocalDateTime beforeAt,
                         Long beforeId, String list, int position, MyUserDetails user) {
        FeedQuery query = FeedQuery.of(tab, tag, q, author, user != null ? user.getUserId() : null);
        FeedPageDto feed = postService.getFeed(query, beforeAt, beforeId, list, position);

        model.addAttribute("posts", feed.getPosts());
        model.addAttribute("next", feed.getNext());
        model.addAttribute("tab", query.tabName());
        model.addAttribute("tag", query.tag());
        model.addAttribute("q", query.q());
        // 빈 안내문은 첫 페이지에만. 다음 페이지가 비어 있는 것은 끝에 닿은 것이지 보여 줄 글이 없는 게 아니다.
        model.addAttribute("firstPage", beforeAt == null && list == null);
    }

    /** 내 저장 목록의 카드 조각. 회원 id를 받지 않고 로그인한 사람 것만 읽는다. 로그인 확인은 SecurityConfig */
    @GetMapping("/api/posts/bookmarks")
    public String bookmarkList(Model model,
                               @RequestParam(required = false)
                               @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeSavedAt,
                               @RequestParam(required = false) Long beforeBookmarkId,
                               @AuthenticationPrincipal MyUserDetails user) {
        FeedPageDto saved = postService.getBookmarks(user.getUserId(), beforeSavedAt, beforeBookmarkId);
        model.addAttribute("posts", saved.getPosts());
        model.addAttribute("next", saved.getNext());
        model.addAttribute("tab", "saved");
        model.addAttribute("firstPage", beforeSavedAt == null);
        return "fragments/postCards :: cards";
    }

    @GetMapping("/posts/{id}/modal")
    public String postDetailModal(@PathVariable Long id, Model model,
                                  @AuthenticationPrincipal MyUserDetails user) {
        Long currentUserId = addCommentViewer(model, id, user);

        PostDetailDto post = postService.getPostDetail(id, currentUserId);
        model.addAttribute("post", post);
        // 댓글 첫 묶음은 이어 받는 묶음과 같은 조각(commentThreads :: threadPage)으로 그린다
        model.addAttribute("comments", post.getComments());
        model.addAttribute("hasNext", post.isHasMoreComments());

        return "fragments/postDetailModal :: modalContent";
    }

    /** 게시글 상세의 원 댓글 다음 묶음. 모달의 댓글 목록 끝이 보이면 불러온다 */
    @GetMapping("/posts/{postId}/comments")
    public String commentThreads(@PathVariable Long postId,
                                 @RequestParam(required = false)
                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeAt,
                                 @RequestParam(required = false) Long beforeId,
                                 Model model, @AuthenticationPrincipal MyUserDetails user) {
        Long currentUserId = addCommentViewer(model, postId, user);
        addCommentPage(model, postService.getRootComments(postId, currentUserId, beforeAt, beforeId));
        return "fragments/commentThreads :: threadPage";
    }

    /** 한 원 댓글의 답글 한 묶음. 답글 보기를 누르면 불러온다 */
    @GetMapping("/posts/{postId}/comments/{parentId}/replies")
    public String commentReplies(@PathVariable Long postId, @PathVariable Long parentId,
                                 @RequestParam(required = false)
                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime afterAt,
                                 @RequestParam(required = false) Long afterId,
                                 Model model, @AuthenticationPrincipal MyUserDetails user) {
        Long currentUserId = addCommentViewer(model, postId, user);
        addCommentPage(model, postService.getReplies(postId, parentId, currentUserId, afterAt, afterId));
        return "fragments/commentThreads :: replyPage";
    }

    /** 방금 쓴 댓글 하나. 모달을 다시 열지 않고 목록에 붙인다 */
    @GetMapping("/posts/{postId}/comments/{commentId}")
    public String newComment(@PathVariable Long postId, @PathVariable Long commentId,
                             Model model, @AuthenticationPrincipal MyUserDetails user) {
        Long currentUserId = addCommentViewer(model, postId, user);
        model.addAttribute("comment", postService.getComment(postId, commentId, currentUserId));
        return "fragments/commentThreads :: newComment";
    }

    /**
     * 댓글 조각이 공통으로 읽는 값(게시글, 보는 사람, 권한)을 모델에 담는다.
     * 수정, 삭제 버튼을 보일지가 이 값으로 정해지므로 모달과 이어 받는 묶음이 같아야 한다.
     */
    private Long addCommentViewer(Model model, Long postId, MyUserDetails user) {
        Long currentUserId = user != null ? user.getUserId() : null;
        model.addAttribute("postId", postId);
        model.addAttribute("currentUserId", currentUserId);
        model.addAttribute("currentUserRole", user != null ? user.getRole() : "USER");
        return currentUserId;
    }

    private void addCommentPage(Model model, CommentPageDto page) {
        model.addAttribute("comments", page.getComments());
        model.addAttribute("hasNext", page.isHasNext());
    }

    @GetMapping("/profile/{userId}")
    public String getProfilePage(@PathVariable Long userId, Model model,
                                 @AuthenticationPrincipal MyUserDetails user) {
        UserProfileDto profile = userService.getActiveProfile(userId);

        Long currentUserId = user != null ? user.getUserId() : null;
        String currentUserRole = user != null ? user.getRole() : "USER";

        // 서로 차단했으면 내가 한 차단이 우선이라 해제할 수 있는 화면을 보여 준다
        boolean blockedByMe = userBlockService.isBlocking(currentUserId, userId);
        boolean blocksMe = userBlockService.isBlocking(userId, currentUserId);

        model.addAttribute("profileUsername", profile.getUsername());
        // 나를 차단한 사람은 사진, 글, 수가 없는 프로필로 보여 차단이 드러나지 않게 한다
        model.addAttribute("profileImageUrl", blocksMe ? null : profile.getProfileImageUrl());
        model.addAttribute("profileSuspended", profile.isSuspended());
        model.addAttribute("profileAdmin", profile.isAdmin());
        model.addAttribute("blockedByMe", blockedByMe);
        model.addAttribute("currentUserRole", currentUserRole);
        model.addAttribute("profileUserId", userId);
        if (blockedByMe) {
            return "profile";
        }

        // 신고 모달의 사유 드롭다운
        model.addAttribute("reportReasons", Report.Reason.values());

        if (blocksMe) {
            model.addAttribute("myPosts", List.of());
            model.addAttribute("postCount", 0);
            model.addAttribute("followerCount", 0);
            model.addAttribute("followingCount", 0);
            model.addAttribute("isFollowing", false);
            return "profile";
        }

        // 게시글은 첫 페이지만 그리고, 나머지는 끝에 닿으면 /feed?author= 로 이어 받는다
        FeedPageDto posts = postService.getFeed(FeedQuery.of(null, null, null, userId, currentUserId), null, null);
        model.addAttribute("myPosts", posts.getPosts());
        model.addAttribute("next", posts.getNext());
        model.addAttribute("postCount", postService.countPosts(userId));

        // 팔로우 정보
        model.addAttribute("followerCount", followService.countFollowers(userId));
        model.addAttribute("followingCount", followService.countFollowing(userId));
        model.addAttribute("isFollowing", followService.isFollowing(currentUserId, userId));

        return "profile";
    }

    /*
     * 아래 /admin 페이지들은 권한 검사를 여기서 하지 않는다.
     * SecurityConfig가 /admin/** 을 ADMIN 전용으로 선언하고 있고,
     * 컨트롤러마다 같은 검사를 복사해두면 새 페이지에서 빠뜨려도 드러나지 않는다.
     */
    @GetMapping("/admin/suspended-users")
    public String suspendedUsersPage(Model model) {
        model.addAttribute("suspendedUsers", userService.getSuspendedUsers());
        return "suspended-users";
    }

    /**
     * 관리자 신고 목록: 신고 한 건이 아니라 피신고자 한 명이 한 줄이다.
     * 대기 중과 처리 완료는 탭으로 나누고, 탭 상태는 쿼리에 남겨
     * 뒤로가기와 새로고침이 그대로 동작하게 한다.
     */
    @GetMapping("/admin/reports")
    public String reportsPage(Model model,
                              @RequestParam(value = "tab", required = false, defaultValue = "pending") String tab) {
        boolean handledTab = "handled".equals(tab);
        model.addAttribute("tab", handledTab ? "handled" : "pending");
        model.addAttribute("reportGroups",
                handledTab ? reportService.getHandledGroups() : reportService.getPendingGroups());
        return "admin-reports";
    }

    /** 관리자 신고 상세: 그 유저가 받은 신고를 한 건씩 */
    @GetMapping("/admin/reports/users/{userId}")
    public String reportDetailPage(@PathVariable Long userId, Model model) {
        UserProfileDto profile = userService.getProfileById(userId);
        List<ReportDetailDto> reports = reportService.getReportsAgainst(userId);

        model.addAttribute("targetUsername", profile.getUsername());
        model.addAttribute("targetUserId", userId);
        model.addAttribute("targetSuspended", profile.isSuspended());
        model.addAttribute("reports", reports);
        model.addAttribute("historyDays", reportService.getReporterHistoryDays());

        /*
         * 전체 반려는 대기 중인 신고를 대상으로 하므로 대기 건이 없으면 할 일이 없다.
         * 숨기지 않고 비활성화하는 이유는 버튼을 빼면 오른쪽 묶음이 짧아지면서
         * 옆의 정지 버튼 위치가 화면마다 달라지기 때문이다.
         * 정지는 대기 건과 무관하게(정지 기간이 끝난 유저를 다시 정지) 쓸 수 있어 그대로 둔다.
         */
        model.addAttribute("hasPending", reports.stream().anyMatch(ReportDetailDto::isPending));

        return "admin-report-detail";
    }

    @GetMapping("/admin/users/{userId}/content")
    public String adminUserContent(@PathVariable Long userId, Model model) {
        UserProfileDto profile = userService.getProfileById(userId);
        model.addAttribute("targetUsername", profile.getUsername());
        model.addAttribute("targetUserId", userId);
        model.addAttribute("posts", postService.getPostsByUserIdWithExtras(userId, null));
        model.addAttribute("comments", commentService.getCommentsByUser(userId));

        return "admin-user-content";
    }

    @GetMapping("/chat")
    public String chatListPage(@AuthenticationPrincipal MyUserDetails user) {
        if (user == null) {
            return "redirect:/login";
        }
        return "chat";
    }

    @GetMapping("/chat/{roomId}")
    public String chatRoomPage(@PathVariable Long roomId, Model model,
                               @AuthenticationPrincipal MyUserDetails user) {
        if (user == null) {
            return "redirect:/login";
        }
        // 화면은 틀만 그린다. 상대와 메시지는 브라우저가 받고, 볼 수 없는 방이면 그때 목록으로 보낸다
        model.addAttribute("roomId", roomId);
        return "chatRoom";
    }
}
