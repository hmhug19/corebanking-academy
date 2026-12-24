package vn.com.coreacademy.learning.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.identity.service.LearningIdentityService.Actor;
import vn.com.coreacademy.identity.service.LearningIdentityService.TeamInfo;
import vn.com.coreacademy.learning.constants.LearningCodes.AuditAction;
import vn.com.coreacademy.learning.constants.LearningCodes.PathStatus;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedPath;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.ManagedStage;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.TeamPath;
import vn.com.coreacademy.learning.dto.LearningPathAdminViews.TeamPathSummary;
import vn.com.coreacademy.learning.dto.LearningPathRequests.CreatePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.SavePath;
import vn.com.coreacademy.learning.dto.LearningPathRequests.StageInput;
import vn.com.coreacademy.learning.entity.LearningPath;
import vn.com.coreacademy.learning.entity.LearningPathStage;
import vn.com.coreacademy.learning.exception.LearningResponseCode;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository;
import vn.com.coreacademy.learning.repository.LearningPathAdminRepository.TeamPathRow;
import vn.com.coreacademy.learning.repository.LearningRepository;
import vn.com.coreacademy.learning.service.LearningAccessPolicy.SearchScope;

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
        Map<Long, String> orgNames = identity.orgNames(teams.stream().map(TeamInfo::orgId).collect(Collectors.toSet()));

        return teams.stream().map(team -> new TeamPath(team.id(), team.name(), team.orgId(),
            orgNames.get(team.orgId()), summary(current.get(team.id())))).toList();
    }

    public ManagedPath get(Long pathId) {
        LearningPath path = managed(access.actor(), pathId);
        return view(path, paths.stages(pathId));
    }

    @Transactional
    public ManagedPath create(CreatePath request) {
        Actor actor = access.actor();
        lock.acquire();
        TeamInfo team = identity.activeTeam(request.teamId());
        access.requireManage(actor, team.orgId(), team.id(), null);
        if (paths.hasLivePath(team.id())) {
            throw BusinessException.field(LearningResponseCode.DUPLICATE, "teamId", "ALREADY_EXISTS",
                "Nhóm này đã có lộ trình đang soạn hoặc đang dùng.");
        }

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

    /** Thay toàn bộ cây trong một lần lưu; chặng đã có giữ nguyên ID để dữ liệu gắn với chặng không bị mất. */
    @Transactional
    public ManagedPath save(Long pathId, SavePath request) {
        Actor actor = access.actor();
        lock.acquire();
        LearningPath path = managed(actor, pathId);
        LearningContentService.version(path, request.expectedVersion());
        if (!PathStatus.DRAFT.equals(path.getStatus())) {
            throw BusinessException.field(ResponseCode.CONFLICT, "status", "INVALID_STATE",
                "Chỉ sửa được lộ trình đang ở trạng thái nháp.");
        }

        path.setName(request.name().strip());
        path.setDescription(optionalText(request.description()));
        repository.save(path, actor.person().id());
        List<LearningPathStage> stages = replaceStages(path, request.stages(), actor.person().id());

        record(actor, AuditAction.PATH_SAVED, path, Map.of("stages", stages.size()));
        repository.flush();
        // Chỉ đổi chặng thì bản ghi lộ trình không đổi; ép tăng version để expectedVersion bảo vệ cả cây.
        repository.incrementVersion(path);
        return view(path, stages);
    }

    private List<LearningPathStage> replaceStages(LearningPath path, List<StageInput> inputs, String actorId) {
        Map<Long, LearningPathStage> existing = new HashMap<>();
        paths.stages(path.getId()).forEach(stage -> existing.put(stage.getId(), stage));
        requireOwnStages(inputs, existing.keySet());

        Set<Long> kept = inputs.stream().map(StageInput::stageId).filter(Objects::nonNull).collect(Collectors.toSet());
        existing.values().stream().filter(stage -> !kept.contains(stage.getId())).forEach(repository::remove);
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

    private LearningPath managed(Actor actor, Long pathId) {
        LearningPath path = repository.require(LearningPath.class, pathId);
        if (path.getOwnerTeamId() == null) {
            throw new BusinessException(LearningResponseCode.NOT_FOUND);
        }
        access.requireManage(actor, path.getOwnerOrgId(), path.getOwnerTeamId(), null);
        return path;
    }

    private ManagedPath view(LearningPath path, List<LearningPathStage> stages) {
        return new ManagedPath(path.getId(), path.getOwnerTeamId(),
            identity.teamNames(Set.of(path.getOwnerTeamId())).get(path.getOwnerTeamId()),
            identity.orgNames(Set.of(path.getOwnerOrgId())).get(path.getOwnerOrgId()),
            path.getName(), path.getDescription(), path.getStatus(), path.getRowVersion(),
            stages.stream().map(stage -> new ManagedStage(stage.getId(), stage.getName(), stage.getDescription(),
                stage.getDueDays())).toList());
    }

    private static TeamPathSummary summary(TeamPathRow row) {
        return row == null ? null : new TeamPathSummary(row.pathId(), row.name(), row.status());
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private void record(Actor actor, String action, LearningPath path, Map<String, Object> changes) {
        audit.record(actor.person().id(), action, AUDIT_ENTITY, path.getId().toString(), path.getOwnerOrgId(), changes);
    }
}
