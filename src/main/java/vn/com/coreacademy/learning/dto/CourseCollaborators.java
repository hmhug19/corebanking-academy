package vn.com.coreacademy.learning.dto;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import io.swagger.v3.oas.annotations.media.Schema;

/** Người cùng soạn của một khóa. Chỉ gồm tên, nhóm và mã cán bộ; không mở danh sách quản trị người dùng. */
public final class CourseCollaborators {
    private CourseCollaborators() {
    }

    public record Collaborator(String userId, String fullName, String teamName,
        @Schema(description = "Là chính người gọi.") boolean me,
        @Schema(description = "false khi người này không còn là người soạn của đơn vị: lời mời không có tác dụng.")
        boolean active,
        Instant invitedAt) {
    }

    public record Candidate(String userId, String fullName, String teamName) {
    }

    public record Invite(@NotBlank @Size(max = 20) String userId) {
    }
}
