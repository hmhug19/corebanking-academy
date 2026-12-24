package vn.com.coreacademy.learning.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.com.coreacademy.audit.service.IdentityAuditService;
import vn.com.coreacademy.common.dto.FieldViolation;
import vn.com.coreacademy.common.dto.PageResponse;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.common.web.PageQuery;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.identity.service.LearningIdentityService.TeamInfo;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathCourseIssue;
import vn.com.coreacademy.learning.constants.LearningCodes.PathMemberState;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.CourseOption;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedCourse;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedPath;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedStage;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.PathEditPreview;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.TeamPath;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.TeamPathSummary;
import vn.com.coreacademy.learning.dto.LearningPathRequests.ChangePathStatus;
import vn.com.coreacademy.learning.dto.LearningPathRequests.CourseInput;
import vn.com.coreacademy.learning.dto.LearningPathRequests.CreatePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.SavePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.StageInput;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathCourse;
import vn.com.coreacademy.learning.entity.LearningPathStage;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.PathCourseRow;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.TeamPathRow;
import vn.com.coreacademy.learning.repository.LearningPathMemberRepository;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.service.LearningAccessPolicy.SearchScope;
import vn.com.coreacademy.learning.service.PathEditImpactReader.EditImpact;
import vn.com.coreacademy.learning.service.PathEditImpactReader.StageTerms;
import vn.com.coreacademy.learning.service.PathStandingReader.MemberStanding;

/**
 * Soạn lộ trình học của nhóm. Quyền là quyền quản lý học tập trên đơn vị và nhóm sở hữu lộ trình; phạm vi OWN không
 * mở được gì ở đây. Lộ trình của cả đơn vị không quản lý qua API này nên trả LEARNING-NOT_FOUND.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class LearningPathAdminService {
    private static final String AUDIT_ENTITY = "learning_path";

    private final LearningRepository repository;
    private final LearningPathAdminRepository paths;
    private final LearningAccessPolicy access;
    private final LearningIdentityService identity;
    private final LearningWriteLock lock;
    private final IdentityAuditService audit;
    private final LearningPathMemberService members;
    private final LearningPathMemberRepository memberRows;
    private final PathStandingReader standings;
    private final PathEditImpactReader impacts;

    public List<TeamPath> teams() {
        Actor actor = access.actor();
        access.requireStaff(actor);
        SearchScope scope = access.searchScope(actor);
        if (!scope.global() && scope.orgIds().isEmpty() && scope.teamIds().isEmpty()) {
            throw new AccessDeniedException("Team scope required");
        }

        List<TeamInfo> teams = identity.activeTeams(scope.global(), scope.orgIds(), scope.teamIds());
        if (teams.isEmpty()) {
            return List.of();
        }
        Map<Long, TeamPathRow> current = paths.currentPaths(teams.stream().map(TeamInfo::id).toList()).stream()
            .collect(Collectors.toMap(TeamPathRow::teamId, Function.identity()));
        Map<Long, List<MemberStanding>> learners = standings.members(
            current.values().stream().map(TeamPathRow::pathId).toList(), Set.of(PathMemberState.ACTIVE), Instant.now())
            .stream().collect(Collectors.groupingBy(standing -> standing.member().getPathId()));
        Map<Long, String> orgNames = identity.orgNames(teams.stream().map(TeamInfo::orgId).collect(Collectors.toSet()));

        return teams.stream().map(team -> new TeamPath(team.id(), team.name(), team.orgId(),
            orgNames.get(team.orgId()), summary(current.get(team.id()), learners))).toList();
    }

    public ManagedPath get(Long pathId) {
        LearningPath path = managed(access.actor(), pathId);
        return view(path, paths.stages(pathId));
    }

    /** Quyền xét trên nhóm; kết quả gồm khóa của cả đơn vị vì lộ trình dùng được khóa của nhóm khác (ADR 0006). */
    public PageResponse<CourseOption> courses(Long teamId, String q, int page, int size) {
        Actor actor = access.actor();
        TeamInfo team = identity.activeTeam(teamId);
        access.requireManage(actor, team.orgId(), team.id(), null);
        return PageResponse.from(paths.usableCourses(team.orgId(), q,
            PageQuery.of(page, size, "title", Set.of("title"))));
    }

    @Transactional
    public ManagedPath create(CreatePath request) {
        Actor actor = access.actor();
        lock.acquire();
        TeamInfo team = identity.activeTeam(request.teamId());
        access.requireManage(actor, team.orgId(), team.id(), null);
        requireNoLivePath(team.id());

        LearningPath path = new LearningPath();
        path.setOwnerOrgId(team.orgId());
        path.setOwnerTeamId(team.id());
        // Lộ trình không bao giờ bị xóa riêng lẻ và khóa ghi chặn hai lượt tạo song song, nên số đếm không lặp lại.
        path.setCode("NHOM-%d-%d".formatted(team.id(), paths.countByTeam(team.id()) + 1));
        path.setName(request.name().strip());
        path.setDescription(optionalText(request.description()));
        path.setStatus(PathStatus.DRAFT);
        repository.save(path, actor.person().id());
        repository.flush();

        record(actor, AuditAction.PATH_CREATED, path, Map.of("teamId", team.id()));
        return view(path, List.of());
    }

    /** Ảnh hưởng của một lần lưu mà không lưu gì; lỗi chặn việc lưu nằm trong kết quả chứ không phải exception. */
    public PathEditPreview preview(Long pathId, SavePath request) {
        PathEdit edit = assess(managed(access.actor(), pathId), request);
        return new PathEditPreview(edit.impact().affected().size(), edit.impact().requiredAdded(),
            edit.impact().requiredRemoved(), edit.problems());
    }

    /**
     * Thay toàn bộ cây trong một lần lưu; chặng đã có giữ nguyên ID để dữ liệu gắn với chặng không bị mất. Với lộ trình
     * đang dùng, tác vụ nền đưa từng người đang theo về khớp cây mới ở lượt kế tiếp.
     */
    @Transactional
    public ManagedPath save(Long pathId, SavePath request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = managed(actor, pathId);
        PathEdit edit = assess(path, request);
        if (!edit.problems().isEmpty()) {
            throw new BusinessException(edit.refusal(), edit.problems());
        }
        members.settle(path, edit.impact().settling(), Instant.now(), actor.person().id());
        Map<Long, LearningPathCourse> existing = paths.courses(pathId).stream()
            .collect(Collectors.toMap(LearningPathCourse::getCourseId, Function.identity()));

        path.setName(request.name().strip());
        path.setDescription(optionalText(request.description()));
        repository.save(path, actor.person().id());
        List<LearningPathStage> stages = replaceStages(path, request.stages(), actor.person().id());
        int courses = replaceCourses(stages, request.stages(), existing, actor.person().id());

        record(actor, AuditAction.PATH_SAVED, path, Map.of("stages", stages.size(), "courses", courses,
            "affectedLearners", edit.impact().affected().size(), "requiredAdded", edit.impact().requiredAdded(),
            "requiredRemoved", edit.impact().requiredRemoved()));
        repository.flush();
        // Chỉ đổi chặng thì bản ghi lộ trình không đổi; ép tăng version để expectedVersion bảo vệ cả cây.
        repository.incrementVersion(path);
        return view(path, stages);
    }

    /**
     * Phát hành lộ trình nháp hoặc đã ngừng dùng. Người đang ở trong nhóm được ghi là đã có mặt cùng transaction, nên
     * chỉ người vào nhóm sau đó mới là người mới. Trả mọi điều kiện còn thiếu trong một lần.
     */
    @Transactional
    public ManagedPath publish(Long pathId, ChangePathStatus request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = managed(actor, pathId);
        LearningContentService.version(path, request.expectedVersion());
        if (PathStatus.PUBLISHED.equals(path.getStatus())) {
            throw invalidState("Lộ trình đang được dùng.");
        }
        if (PathStatus.ARCHIVED.equals(path.getStatus())) {
            requireNoLivePath(path.getOwnerTeamId());
        }
        List<LearningPathStage> stages = paths.stages(pathId);
        Map<Long, List<PathCourseRow>> courses = coursesByStage(path);
        List<FieldViolation> problems = missingRequired(stages.stream().map(stage ->
            courses.getOrDefault(stage.getId(), List.of()).stream().anyMatch(PathCourseRow::required)).toList());
        problems.addAll(courseIssues(stages, courses));
        if (!problems.isEmpty()) {
            throw new BusinessException(LearningResponseCode.PATH_NOT_PUBLISHABLE, problems);
        }

        path.setStatus(PathStatus.PUBLISHED);
        repository.save(path, actor.person().id());
        int existing = members.recordExisting(path, actor.person().id());
        record(actor, AuditAction.PATH_PUBLISHED, path, Map.of("existingMembers", existing));
        repository.flush();
        return view(path, stages);
    }

    @Transactional
    public ManagedPath archive(Long pathId, ChangePathStatus request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = managed(actor, pathId);
        LearningContentService.version(path, request.expectedVersion());
        if (!PathStatus.PUBLISHED.equals(path.getStatus())) {
            throw invalidState("Chỉ ngừng được lộ trình đang dùng.");
        }

        path.setStatus(PathStatus.ARCHIVED);
        repository.save(path, actor.person().id());
        record(actor, AuditAction.PATH_ARCHIVED, path, Map.of());
        repository.flush();
        return view(path, paths.stages(pathId));
    }

    /** problems rỗng là lưu được; refusal là mã lỗi khi lưu mà còn problems. */
    private record PathEdit(List<FieldViolation> problems, LearningResponseCode refusal, EditImpact impact) {
    }

    /**
     * Xét một lần lưu trước khi đổi gì, dùng chung cho xem trước và lưu. Lộ trình đang dùng phải giữ đủ điều kiện phát
     * hành; riêng khóa đã nằm trong lộ trình rồi mới tạm dừng thì không chặn, vì chặng chỉ chờ khóa đó mở lại.
     */
    private PathEdit assess(LearningPath path, SavePath request) {
        LearningContentService.version(path, request.expectedVersion());
        if (PathStatus.ARCHIVED.equals(path.getStatus())) {
            throw invalidState("Phát hành lại lộ trình trước khi sửa.");
        }
        List<LearningPathStage> stages = paths.stages(path.getId());
        requireOwnStages(request.stages(), stages.stream().map(LearningPathStage::getId).collect(Collectors.toSet()));
        Map<Long, Map<Long, Boolean>> courses = new HashMap<>();
        Set<Long> existing = new HashSet<>();
        for (LearningPathCourse course : paths.courses(path.getId())) {
            courses.computeIfAbsent(course.getStageId(), id -> new HashMap<>())
                .put(course.getCourseId(), course.isRequired());
            existing.add(course.getCourseId());
        }

        List<FieldViolation> problems = invalidCourses(path, request.stages(), existing);
        LearningResponseCode refusal = problems.isEmpty() ? LearningResponseCode.PATH_NOT_PUBLISHABLE
            : LearningResponseCode.INVALID_REFERENCE;
        if (PathStatus.PUBLISHED.equals(path.getStatus())) {
            problems.addAll(missingRequired(request.stages().stream()
                .map(stage -> stage.courses().stream().anyMatch(CourseInput::required)).toList()));
        }

        List<StageTerms> current = stages.stream().map(stage -> new StageTerms(stage.getId(), stage.getDueDays(),
            courses.getOrDefault(stage.getId(), Map.of()))).toList();
        List<StageTerms> proposed = request.stages().stream().map(stage -> new StageTerms(stage.stageId(),
            stage.dueDays(), stage.courses().stream().collect(Collectors.toMap(CourseInput::courseId,
                CourseInput::required, (first, repeated) -> first)))).toList();
        return new PathEdit(problems, refusal, impacts.read(path, current, proposed));
    }

    /** hasRequired: từng chặng theo thứ tự có khóa bắt buộc hay không. */
    private static List<FieldViolation> missingRequired(List<Boolean> hasRequired) {
        List<FieldViolation> problems = new ArrayList<>();
        if (hasRequired.isEmpty()) {
            problems.add(new FieldViolation("stages", "REQUIRED", "Lộ trình cần ít nhất một chặng."));
        }
        for (int i = 0; i < hasRequired.size(); i++) {
            if (!hasRequired.get(i)) {
                problems.add(new FieldViolation("stages[" + i + "].courses", "REQUIRED",
                    "Chặng cần ít nhất một khóa bắt buộc."));
            }
        }
        return problems;
    }

    private static List<FieldViolation> courseIssues(List<LearningPathStage> stages,
                                                     Map<Long, List<PathCourseRow>> courses) {
        List<FieldViolation> problems = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            List<PathCourseRow> rows = courses.getOrDefault(stages.get(i).getId(), List.of());
            for (int j = 0; j < rows.size(); j++) {
                String issue = rows.get(j).issue();
                if (issue != null) {
                    problems.add(new FieldViolation("stages[" + i + "].courses[" + j + "]",
                        issue.toUpperCase(Locale.ROOT), issueMessage(issue)));
                }
            }
        }
        return problems;
    }

    private static String issueMessage(String issue) {
        return switch (issue) {
            case PathCourseIssue.OTHER_ORG -> "Khóa không thuộc đơn vị của lộ trình.";
            case PathCourseIssue.PAUSED -> "Khóa đang tạm dừng.";
            case PathCourseIssue.ARCHIVED -> "Khóa đã lưu trữ.";
            case PathCourseIssue.UNPUBLISHED -> "Khóa chưa xuất bản.";
            default -> "Lĩnh vực, chương trình hoặc phân hệ của khóa chưa mở.";
        };
    }

    /**
     * Khóa mới thêm phải giao được. Nhờ vậy người quản lý một nhóm cũng không dò được tên khóa chưa xuất bản hoặc của
     * đơn vị khác bằng cách lưu mã khóa. Khóa đã nằm trong lộ trình rồi mới tạm dừng thì vẫn lưu được.
     */
    private List<FieldViolation> invalidCourses(LearningPath path, List<StageInput> stages, Set<Long> existing) {
        Set<Long> added = stages.stream().flatMap(stage -> stage.courses().stream()).map(CourseInput::courseId)
            .filter(id -> !existing.contains(id)).collect(Collectors.toSet());
        Set<Long> usable = Set.copyOf(paths.usableCourseIds(path.getOwnerOrgId(), added));

        Set<Long> seen = new HashSet<>();
        List<FieldViolation> problems = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            List<CourseInput> courses = stages.get(i).courses();
            for (int j = 0; j < courses.size(); j++) {
                Long id = courses.get(j).courseId();
                String field = "stages[" + i + "].courses[" + j + "]";
                if (!seen.add(id)) {
                    problems.add(new FieldViolation(field, "DUPLICATE", "Khóa đã có trong lộ trình."));
                } else if (added.contains(id) && !usable.contains(id)) {
                    problems.add(new FieldViolation(field, "INVALID_REFERENCE",
                        "Khóa không còn mở hoặc không thuộc đơn vị của lộ trình."));
                }
            }
        }
        return problems;
    }

    /** Khóa còn lại giữ nguyên bản ghi kể cả khi sang chặng khác. Trả số khóa của lộ trình. */
    private int replaceCourses(List<LearningPathStage> stages, List<StageInput> inputs,
                               Map<Long, LearningPathCourse> existing, String actorId) {
        Set<Long> kept = inputs.stream().flatMap(stage -> stage.courses().stream()).map(CourseInput::courseId)
            .collect(Collectors.toSet());
        existing.values().stream().filter(course -> !kept.contains(course.getCourseId())).forEach(repository::remove);
        // (stage_id, sort_no) là duy nhất ở từng câu lệnh: mọi khóa rời vị trí cũ trước, như freePositions với chặng.
        int parked = 0;
        for (LearningPathCourse course : existing.values()) {
            if (kept.contains(course.getCourseId())) {
                course.setSortNo(--parked);
            }
        }
        repository.flush();

        for (int i = 0; i < inputs.size(); i++) {
            List<CourseInput> courses = inputs.get(i).courses();
            for (int j = 0; j < courses.size(); j++) {
                CourseInput input = courses.get(j);
                LearningPathCourse course = existing.getOrDefault(input.courseId(), new LearningPathCourse());
                course.setPathId(stages.get(i).getPathId());
                course.setStageId(stages.get(i).getId());
                course.setCourseId(input.courseId());
                course.setRequired(input.required());
                course.setSortNo(j + 1);
                repository.save(course, actorId);
            }
        }
        return kept.size();
    }

    private List<LearningPathStage> replaceStages(LearningPath path, List<StageInput> inputs, String actorId) {
        Map<Long, LearningPathStage> existing = new HashMap<>();
        paths.stages(path.getId()).forEach(stage -> existing.put(stage.getId(), stage));

        Set<Long> kept = inputs.stream().map(StageInput::stageId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<LearningPathStage> removed = existing.values().stream()
            .filter(stage -> !kept.contains(stage.getId())).toList();
        if (!removed.isEmpty()) {
            memberRows.forgetStages(removed.stream().map(LearningPathStage::getId).toList());
            removed.forEach(repository::remove);
        }
        freePositions(inputs, existing);

        List<LearningPathStage> saved = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            StageInput input = inputs.get(i);
            LearningPathStage stage = input.stageId() == null ? new LearningPathStage() : existing.get(input.stageId());
            stage.setPathId(path.getId());
            stage.setName(input.name().strip());
            stage.setDescription(optionalText(input.description()));
            stage.setDueDays(input.dueDays());
            stage.setSortNo(i + 1);
            saved.add(repository.save(stage, actorId));
        }
        return saved;
    }

    private static void requireOwnStages(List<StageInput> inputs, Set<Long> existing) {
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < inputs.size(); i++) {
            Long id = inputs.get(i).stageId();
            if (id != null && (!existing.contains(id) || !seen.add(id))) {
                throw BusinessException.field(LearningResponseCode.INVALID_REFERENCE, "stages[" + i + "].stageId",
                    "INVALID_REFERENCE", "Chặng không thuộc lộ trình này hoặc bị lặp lại.");
            }
        }
    }

    /**
     * (path_id, sort_no) là duy nhất và được kiểm tra ở từng câu lệnh, nên chặng đổi chỗ phải rời vị trí cũ (tạm mang
     * số âm) trước khi chặng khác vào đó. Flush cũng thực hiện các lệnh xóa đang chờ.
     */
    private void freePositions(List<StageInput> inputs, Map<Long, LearningPathStage> existing) {
        for (int i = 0; i < inputs.size(); i++) {
            LearningPathStage stage = existing.get(inputs.get(i).stageId());
            if (stage != null && stage.getSortNo() != i + 1) {
                stage.setSortNo(-(i + 1));
            }
        }
        repository.flush();
    }

    private void requireNoLivePath(Long teamId) {
        if (paths.hasLivePath(teamId)) {
            throw BusinessException.field(LearningResponseCode.DUPLICATE, "teamId", "ALREADY_EXISTS",
                "Nhóm này đã có lộ trình đang soạn hoặc đang dùng.");
        }
    }

    private static BusinessException invalidState(String message) {
        return BusinessException.field(ResponseCode.CONFLICT, "status", "INVALID_STATE", message);
    }

    /** Lộ trình của nhóm mà người gọi quản lý; mọi thao tác trên một lộ trình đều đi qua đây. */
    LearningPath managed(Actor actor, Long pathId) {
        LearningPath path = repository.require(LearningPath.class, pathId);
        if (path.getOwnerTeamId() == null) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        access.requireManage(actor, path.getOwnerOrgId(), path.getOwnerTeamId(), null);
        return path;
    }

    private Map<Long, List<PathCourseRow>> coursesByStage(LearningPath path) {
        return paths.courseRows(path.getId(), path.getOwnerOrgId()).stream()
            .collect(Collectors.groupingBy(PathCourseRow::stageId));
    }

    private ManagedPath view(LearningPath path, List<LearningPathStage> stages) {
        Map<Long, List<PathCourseRow>> courses = coursesByStage(path);
        return new ManagedPath(path.getId(), path.getOwnerTeamId(),
            identity.teamNames(Set.of(path.getOwnerTeamId())).get(path.getOwnerTeamId()),
            identity.orgNames(Set.of(path.getOwnerOrgId())).get(path.getOwnerOrgId()),
            path.getName(), path.getDescription(), path.getStatus(), path.getRowVersion(),
            stages.stream().map(stage -> new ManagedStage(stage.getId(), stage.getName(), stage.getDescription(),
                stage.getDueDays(), courses.getOrDefault(stage.getId(), List.of()).stream()
                    .map(row -> new ManagedCourse(row.courseId(), row.code(), row.title(), row.required(), row.issue()))
                    .toList())).toList());
    }

    private static TeamPathSummary summary(TeamPathRow row, Map<Long, List<MemberStanding>> learners) {
        if (row == null) {
            return null;
        }
        List<MemberStanding> active = learners.getOrDefault(row.pathId(), List.of());
        return new TeamPathSummary(row.pathId(), row.name(), row.status(), active.size(),
            (int) active.stream().filter(MemberStanding::overdue).count());
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private void record(Actor actor, String action, LearningPath path, Map<String, Object> changes) {
        audit.record(actor.person().id(), action, AUDIT_ENTITY, path.getId().toString(), path.getOwnerOrgId(), changes);
    }
}
