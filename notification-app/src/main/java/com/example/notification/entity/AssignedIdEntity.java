package com.example.notification.entity;

import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

/**
 * 앱이 id(문자열 키)를 직접 정하는 엔티티의 부모.
 *
 * id가 이미 있으면 Spring Data의 save는 새 줄인지 몰라서 먼저 SELECT로 확인한 뒤 INSERT한다.
 * 소비자는 이벤트마다 이 저장을 하므로 그 SELECT가 반영 한 건마다 하나씩 더 붙는다.
 * 새로 만든 객체임을 알려 주면 바로 INSERT만 나간다.
 */
@MappedSuperclass
public abstract class AssignedIdEntity implements Persistable<String> {

    @Transient
    private boolean isNew = true;

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostPersist
    @PostLoad
    void markNotNew() {
        isNew = false;
    }
}
