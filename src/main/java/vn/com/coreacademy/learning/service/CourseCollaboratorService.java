package vn.com.coreacademy.learning.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.AuthorSearch;
import vn.com.coreacademy.identity.service.LearningIdentityService.Person;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningLimits;
import vn.com.coreacademy.learning.dto.CourseCollaborators.Candidate;
import vn.com.coreacademy.learning.dto.CourseCollaborators.Collaborator;
import vn.com.coreacademy.learning.entity.Course;
import vn.com.coreacademy.learning.entity.CourseCollaborator;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningRepository;

/**
 * Người cùng soạn: người quản lý khóa mời, gỡ; người được mời tự rời. Không cần chấp nhận lời mời. Quyền viết được
 * tính lại ở mỗi lần dùng ({@link LearningAccessPolicy#canWrite}), nên mất vai trò hay chuyển đơn vị là hết quyền ngay.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseCollaboratorService {
    private static final int CANDIDATES = 20;

    private final LearningRepository repository;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningWriteLock writeLock;
    private final IdentityAuditService audit;

    public List<Collaborator> list(Long courseId) {
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        access.requireWrite(actor, course);
        List<CourseCollaborator> rows = repository.collaborators(courseId);
        Map<String, Person> people = identity.people(rows.stream().map(CourseCollaborator::getUserId).toList());
        Map<Long, String> teams = identity.teamNames(people.values().stream().map(Person::teamId)
            .filter(Objects::nonNull).collect(Collectors.toSet()));
        Set<String> authors = identity.activeAuthors(course.getOwnerOrgId(), people.keySet());
        return rows.stream().filter(row -> people.containsKey(row.getUserId())).map(row -> {
            Person person = people.get(row.getUserId());
            return new Collaborator(person.id(), person.name(), teams.get(person.teamId()),
                person.id().equals(actor.person().id()), authors.contains(person.id()), row.getCreateTime());
        }).toList();
    }

    /** Giảng viên, quản trị đang hoạt động của đơn vị sở hữu khóa, chưa quản lý khóa và chưa được mời. */
    public List<Candidate> candidates(Long courseId, String q) {
        Course course = managed(courseId);
        return identity.authors(search(course, q, null), CANDIDATES).stream()
            .map(author -> new Candidate(author.id(), author.fullName(), author.teamName())).toList();
    }

    @Transactional
    public void invite(Long courseId, String userId) {
        Course course = managed(courseId);
        writeLock.acquire();
        if (repository.collaborator(courseId, userId).isPresent()) {
            // Bấm hai lần hoặc hai người cùng mời: kết quả đã đúng như mong muốn.
            return;
        }
        if (repository.collaborators(courseId).size() >= LearningLimits.MAX_COLLABORATORS_PER_COURSE) {
            throw BusinessException.validation("userId", "TOO_MANY", "Khóa học đã có đủ %d người cùng soạn."
                .formatted(LearningLimits.MAX_COLLABORATORS_PER_COURSE));
        }
        if (identity.authors(search(course, null, userId), 1).isEmpty()) {
            throw BusinessException.field(LearningResponseCode.INVALID_REFERENCE, "userId", "INVALID_VALUE",
                "Chỉ mời được giảng viên hoặc quản trị đang hoạt động của đơn vị và chưa quản lý khóa này.");
        }
        String actor = access.actor().person().id();
        CourseCollaborator row = new CourseCollaborator();
        row.setCourseId(courseId);
        row.setUserId(userId);
        repository.save(row, actor);
        record(actor, AuditAction.COLLABORATOR_INVITED, course, userId);
    }

    /** Người quản lý gỡ bất kỳ ai; người khác chỉ tự rời, kể cả khi lời mời của họ đã hết tác dụng. */
    @Transactional
    public void remove(Long courseId, String userId) {
        var actor = access.actor();
        Course course = repository.require(Course.class, courseId);
        boolean leaving = actor.person().id().equals(userId);
        if (!leaving) {
            access.requireManage(actor, course);
        }
        writeLock.acquire();
        repository.collaborator(courseId, userId).ifPresent(row -> {
            repository.remove(row);
            record(actor.person().id(), leaving ? AuditAction.COLLABORATOR_LEFT : AuditAction.COLLABORATOR_REMOVED,
                course, userId);
        });
    }

    private Course managed(Long courseId) {
        Course course = repository.require(Course.class, courseId);
        access.requireManage(access.actor(), course);
        return course;
    }

    private AuthorSearch search(Course course, String q, String userId) {
        List<String> invited = repository.collaborators(course.getId()).stream().map(CourseCollaborator::getUserId)
            .toList();
        return new AuthorSearch(course.getOwnerOrgId(), course.getOwnerTeamId(), course.getOwnerUserId(), q, userId,
            invited);
    }

    private void record(String actor, String action, Course course, String userId) {
        audit.record(actor, action, "course", course.getId().toString(), course.getOwnerOrgId(),
            Map.of("userId", userId));
    }
}
