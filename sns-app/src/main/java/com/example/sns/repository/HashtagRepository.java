package com.example.sns.repository;

import com.example.sns.entity.Hashtag;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface HashtagRepository extends JpaRepository<Hashtag, Long> {
    /** 여러 이름의 태그를 한 번에 찾는다. 없는 이름은 결과에 없다 */
    List<Hashtag> findByNameIn(Collection<String> names);

    /**
     * 없으면 만들고, 다른 트랜잭션이 먼저 만들었으면 아무것도 바꾸지 않는다.
     * 그냥 INSERT 하면 조회한 뒤 그사이 다른 글이 만든 태그가 유니크 제약에 걸려 글까지 롤백된다
     */
    @Modifying
    @Query(value = "INSERT INTO hashtag (name, created_at) VALUES (:name, :createdAt) "
            + "ON DUPLICATE KEY UPDATE name = name", nativeQuery = true)
    void insertIfAbsent(@Param("name") String name, @Param("createdAt") LocalDateTime createdAt);

    /** MySQL의 REPEATABLE READ에서 일반 SELECT는 다른 트랜잭션이 방금 커밋한 태그를 못 볼 수 있어 잠금 읽기를 한다 */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT h FROM Hashtag h WHERE h.name IN :names")
    List<Hashtag> findByNameInForShare(@Param("names") Collection<String> names);

    /**
     * 검색어가 포함된 태그를 게시글이 많은 순으로 찾는다.
     * 연결된 게시글이 하나도 없는 태그(글이 지워진 경우)는 제외한다.
     */
    @Query("SELECT h.name, COUNT(ph) FROM Hashtag h "
            + "JOIN PostHashtag ph ON ph.hashtag = h "
            + "WHERE LOWER(h.name) LIKE LOWER(CONCAT('%', :keyword, '%')) "
            + "GROUP BY h.name "
            + "ORDER BY COUNT(ph) DESC, h.name ASC")
    List<Object[]> searchByKeyword(@Param("keyword") String keyword, Pageable pageable);
}
