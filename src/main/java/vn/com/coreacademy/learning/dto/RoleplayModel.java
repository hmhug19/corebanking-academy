package vn.com.coreacademy.learning.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Kịch bản của chế độ Nhập vai trên khối Mô phỏng luồng: Vai học viên đảm nhận và các quyết định của Vai. Tài liệu này
 * chứa đáp án nên chỉ trả cho người soạn khóa. Quy tắc: xem {@code RoleplayRules}.
 */
@Schema(description = "Kịch bản Nhập vai của khối flow, gồm cả đáp án; chỉ có ở cây khóa của người soạn "
    + "(xem docs/api/LEARNING.md).")
public record RoleplayModel(Integer version,
                            @Schema(description = "Mã do trình soạn sinh một lần, giữ qua mọi lần lưu và phiên bản.")
                            String key,
                            @Schema(description = "Mã Đối tượng học viên nhập vai; null khi chưa chọn.", nullable = true)
                            String role,
                            String context, List<Decision> decisions) {

    /** Một quyết định của Vai, hỏi trước khi Bước chuyển {@code step} chạy. */
    public record Decision(String id, String step,
                           @Schema(description = "Tình huống Vai phải xử lý; null khi chỉ là lượt của Vai.",
                               nullable = true) Situation situation,
                           String prompt, List<Option> options) {
    }

    public record Situation(String title, String text) {
    }

    /** Một lựa chọn: nơi nhận {@code target} (null = Vai tự xử lý), hậu quả và giải thích. */
    public record Option(String id, String label, String target, Boolean right, String consequence, String why) {
    }
}
