package com.example.dm.repository;

import com.example.dm.entity.DmBlock;
import java.util.Collection;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DmBlockRepository extends JpaRepository<DmBlock, DmBlock.Key> {

    /** 조건부 UPDATE를 쓰는 이유는 DmMemberRepository와 같다 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DmBlock b SET b.version = :version, b.blocked = :blocked "
            + "WHERE b.id = :id AND b.version < :version")
    int updateIfNewer(@Param("id") DmBlock.Key id, @Param("version") long version,
                      @Param("blocked") boolean blocked);

    boolean existsByIdAndBlockedTrue(DmBlock.Key id);

    /** candidates 중 userId를 차단한 사람 */
    @Query("SELECT b.id.blockerId FROM DmBlock b WHERE b.blocked = true "
            + "AND b.id.blockedId = :userId AND b.id.blockerId IN :candidates")
    Set<Long> findBlockersOf(@Param("userId") Long userId, @Param("candidates") Collection<Long> candidates);

    /** candidates 중 userId가 차단한 사람 */
    @Query("SELECT b.id.blockedId FROM DmBlock b WHERE b.blocked = true "
            + "AND b.id.blockerId = :userId AND b.id.blockedId IN :candidates")
    Set<Long> findBlockedBy(@Param("userId") Long userId, @Param("candidates") Collection<Long> candidates);

    /*
     * 탈퇴 정리. 두 방향을 OR 하나로 지우면 MySQL이 인덱스를 못 쓰고 전체 행을 잠글 수 있어 나눈다.
     * 벌크 DELETE를 영속성 컨텍스트를 비우지 않고 하는 이유는 ChatService.deleteAllOf와 같다.
     */

    @Modifying
    @Query("DELETE FROM DmBlock b WHERE b.id.blockerId = :userId")
    void deleteByBlockerId(@Param("userId") Long userId);

    @Modifying
    @Query("DELETE FROM DmBlock b WHERE b.id.blockedId = :userId")
    void deleteByBlockedId(@Param("userId") Long userId);
}
