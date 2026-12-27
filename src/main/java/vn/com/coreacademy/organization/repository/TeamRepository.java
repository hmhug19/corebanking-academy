package vn.com.coreacademy.organization.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import vn.com.coreacademy.common.persistence.IdCount;
import vn.com.coreacademy.organization.entity.Team;

public interface TeamRepository extends JpaRepository<Team, Long> {
    Page<Team> findByOrgId(Long orgId, Pageable pageable);

    long countByOrgId(Long orgId);

    @Query("""
        select t.orgId as id, count(t) as total
        from Team t
        where t.orgId in :ids
        group by t.orgId
        """)
    List<IdCount> countTeamsByOrgIds(@Param("ids") Collection<Long> ids);

    /** Nhóm đang hoạt động trong đơn vị đang hoạt động: tất cả, hoặc thuộc các đơn vị hay đúng các nhóm đã cho. */
    @Query("""
        select t
        from Team t
        join t.organization o
        where t.status = 'active' and o.status = 'active'
            and (:all = true or t.orgId in :orgIds or t.id in :teamIds)
        order by o.name, o.id, t.name, t.id
        """)
    List<Team> findActiveInScope(@Param("all") boolean all, @Param("orgIds") Collection<Long> orgIds,
                                 @Param("teamIds") Collection<Long> teamIds);

    interface ExistingCode {
        Long getOrgId();

        String getCode();
    }

    @Query("""
        select t.orgId as orgId, lower(t.code) as code
        from Team t
        where t.orgId in :orgIds
            and lower(t.code) in :codes
        """)
    List<ExistingCode> findExistingCodes(@Param("orgIds") Collection<Long> orgIds,
                                         @Param("codes") Collection<String> codes);

    boolean existsByOrgIdAndCodeIgnoreCaseAndIdNot(Long orgId, String code, Long id);
}
