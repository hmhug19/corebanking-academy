package vn.com.coreacademy.learning.controller;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.com.coreacademy.common.dto.BaseResponse;
import vn.com.coreacademy.common.web.StandardApiErrors;
import vn.com.coreacademy.learning.dto.CourseCollaborators;
import vn.com.coreacademy.learning.service.CourseCollaboratorService;

@RestController
@RequestMapping(value = "/api/v1/courses/{courseId}/collaborators", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Co-authoring", description = "Đồng biên soạn bản nháp khóa học")
@StandardApiErrors
@Validated
@RequiredArgsConstructor
public class CourseCollaboratorController {
    private final CourseCollaboratorService collaborators;

    @GetMapping
    @Operation(summary = "Người cùng soạn của khóa",
        description = "Người quản lý khóa và người cùng soạn đều xem được.")
    public BaseResponse<List<CourseCollaborators.Collaborator>> list(@PathVariable @Positive Long courseId) {
        return BaseResponse.ok(collaborators.list(courseId));
    }

    @GetMapping("/candidates")
    @Operation(summary = "Tìm người có thể mời cùng soạn", description = """
        Chỉ người quản lý khóa. Tối đa 20 giảng viên, quản trị đang hoạt động của đơn vị sở hữu khóa, tìm theo tên, mã
        cán bộ hoặc nhóm; không gồm người đã quản lý khóa và người đã được mời.
        """)
    public BaseResponse<List<CourseCollaborators.Candidate>> candidates(@PathVariable @Positive Long courseId,
        @RequestParam(required = false) @Size(max = 100) String q) {
        return BaseResponse.ok(collaborators.candidates(courseId, q));
    }

    @PostMapping
    @Operation(summary = "Mời một người cùng soạn", description = """
        Có hiệu lực ngay, không cần chấp nhận. Người được mời viết được bản nháp nhưng không quản lý khóa. Mời lại người
        đã có thì không đổi gì.
        """)
    public BaseResponse<List<CourseCollaborators.Collaborator>> invite(@PathVariable @Positive Long courseId,
        @Valid @RequestBody CourseCollaborators.Invite request) {
        collaborators.invite(courseId, request.userId());
        return BaseResponse.ok(collaborators.list(courseId));
    }

    @DeleteMapping("/{userId}")
    @Operation(summary = "Gỡ người cùng soạn, hoặc tự rời khóa", description = """
        Người quản lý khóa gỡ được mọi người; người cùng soạn chỉ gỡ được chính mình. Phần đã lưu vẫn còn trong khóa.
        """)
    public BaseResponse<Void> remove(@PathVariable @Positive Long courseId,
                                     @PathVariable @NotBlank @Size(max = 20) String userId) {
        collaborators.remove(courseId, userId);
        return BaseResponse.ok();
    }
}
