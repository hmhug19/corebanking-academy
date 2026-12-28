package vn.com.coreacademy.learning.mapper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import vn.com.coreacademy.learning.dto.RoleplayModel;

/** Chuyển Kịch bản Nhập vai giữa cột jsonb {@code lesson_blocks.roleplay_model} và {@link RoleplayModel}. */
public final class RoleplayModelJson {
    private static final ObjectMapper JSON = new ObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private RoleplayModelJson() {
    }

    public static boolean present(JsonNode column) {
        return column != null && !column.isNull() && !column.isMissingNode();
    }

    public static RoleplayModel read(JsonNode column) {
        return present(column) ? JSON.convertValue(column, RoleplayModel.class) : null;
    }

    /** Đọc từ cột jsonb lấy bằng SQL thuần; null khi cột trống. */
    public static RoleplayModel parse(String column) {
        try {
            return column == null ? null : JSON.readValue(column, RoleplayModel.class);
        } catch (JsonProcessingException ex) {
            // Không kèm ex: thông báo của Jackson trích nguyên nội dung cột.
            throw new IllegalStateException("Stored RoleplayModel is not readable");
        }
    }

    public static JsonNode column(RoleplayModel roleplay) {
        return roleplay == null ? null : JSON.valueToTree(roleplay);
    }
}
