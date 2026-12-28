package vn.com.coreacademy.learning.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import vn.com.coreacademy.common.dto.FieldViolation;
import vn.com.coreacademy.learning.constants.LearningCodes.CompletionMode;
import vn.com.coreacademy.learning.dto.FlowModel;
import vn.com.coreacademy.learning.dto.FlowModel.FlowObject;
import vn.com.coreacademy.learning.dto.FlowModel.FlowStep;
import vn.com.coreacademy.learning.dto.RoleplayModel;
import vn.com.coreacademy.learning.dto.RoleplayModel.Decision;
import vn.com.coreacademy.learning.dto.RoleplayModel.Option;

/**
 * Những gì Kịch bản Nhập vai còn thiếu để xuất bản. Xuất bản và bước kiểm tra của trợ lý soạn khóa cùng gọi lớp này nên
 * không thể nói khác nhau. Đầu vào là Kịch bản đã lưu, tức đã qua {@link RoleplayRules}: các chuỗi không null.
 */
public final class RoleplayPublishRules {
    private static final int MIN_OPTIONS = 2;
    private static final String REQUIRED = "REQUIRED";
    private static final String MISSING = "NOT_FOUND";

    private final FlowModel flow;
    private final RoleplayModel roleplay;
    private final Set<String> objects;
    private final Map<String, Integer> stepNumbers = new HashMap<>();
    private final List<FieldViolation> problems = new ArrayList<>();

    private RoleplayPublishRules(FlowModel flow, RoleplayModel roleplay) {
        this.flow = flow;
        this.roleplay = roleplay;
        this.objects = flow.objects().stream().map(FlowObject::id).collect(Collectors.toSet());
        for (FlowStep step : flow.steps()) {
            stepNumbers.put(step.id(), stepNumbers.size() + 1);
        }
    }

    /**
     * Mọi lỗi cùng lúc, đường dẫn bắt đầu bằng {@code roleplay}; khối chỉ để xem thì không có lỗi. Khối bắt hoàn thành
     * Nhập vai mà không có Kịch bản thì học viên không có cách nào học xong.
     */
    public static List<FieldViolation> problems(String completionMode, FlowModel flow, RoleplayModel roleplay) {
        if (roleplay == null && CompletionMode.ROLEPLAY.equals(completionMode)) {
            return List.of(new FieldViolation("roleplay", REQUIRED,
                "cần hoàn thành nhập vai nhưng chưa có Kịch bản."));
        }
        if (flow == null || roleplay == null) {
            return List.of();
        }
        RoleplayPublishRules rules = new RoleplayPublishRules(flow, roleplay);
        rules.check();

        return List.copyOf(rules.problems);
    }

    private void check() {
        if (roleplay.role() == null) {
            add("role", REQUIRED, "chưa chọn Vai cho Nhập vai.");
        } else if (!objects.contains(roleplay.role())) {
            add("role", MISSING, "Vai không còn trong luồng.");
        }
        if (roleplay.context().isBlank()) {
            add("context", REQUIRED, "chưa có bối cảnh cho Nhập vai.");
        }
        if (roleplay.decisions().isEmpty()) {
            add("decisions", REQUIRED, "Kịch bản chưa có quyết định nào.");
        }
        for (int i = 0; i < roleplay.decisions().size(); i++) {
            decision(i, roleplay.decisions().get(i));
        }
    }

    private void decision(int index, Decision decision) {
        String at = "decisions[" + index + "].";
        Integer number = stepNumbers.get(decision.step());
        String name = number == null ? "quyết định thứ " + (index + 1) : "quyết định ở bước " + number;
        if (number == null) {
            add(at + "step", MISSING, name + " gắn với một bước không còn trong luồng.");
        }
        situation(at + "situation", decision, number, name);

        List<Option> options = decision.options();
        if (options.size() < MIN_OPTIONS) {
            add(at + "options", REQUIRED, name + " cần ít nhất " + MIN_OPTIONS + " lựa chọn.");
        } else if (options.stream().noneMatch(Option::right)) {
            add(at + "options", REQUIRED, name + " chưa có đáp án đúng.");
        }
        for (int i = 0; i < options.size(); i++) {
            option(at + "options[" + i + "].", options.get(i), name + ", lựa chọn " + (i + 1));
        }
    }

    private void situation(String at, Decision decision, Integer number, String name) {
        if (decision.situation() != null) {
            String where = number == null ? "Tình huống của " + name : "Tình huống ở bước " + number;
            if (decision.situation().title().isBlank()) {
                add(at + ".title", REQUIRED, where + " chưa có tên.");
            }
            if (decision.situation().text().isBlank()) {
                add(at + ".text", REQUIRED, where + " chưa có nội dung.");
            }
        } else if (number != null && objects.contains(roleplay.role())
            && !roleplay.role().equals(flow.steps().get(number - 1).from())) {
            // Không có Tình huống thì Vai chẳng có gì để xử lý ở bước của đối tượng khác.
            add(at, REQUIRED, "bước " + number
                + " không do Vai thực hiện nên quyết định ở bước này cần một Tình huống.");
        }
    }

    private void option(String at, Option option, String name) {
        if (option.label().isBlank()) {
            add(at + "label", REQUIRED, name + " chưa có tên.");
        }
        if (option.consequence().isBlank()) {
            add(at + "consequence", REQUIRED, name + " chưa có hậu quả.");
        }
        if (option.why().isBlank()) {
            add(at + "why", REQUIRED, name + " chưa có giải thích.");
        }
        if (option.target() != null && !objects.contains(option.target())) {
            add(at + "target", MISSING, name + " gửi tới một đối tượng không còn trong luồng.");
        }
    }

    private void add(String field, String code, String message) {
        problems.add(new FieldViolation("roleplay." + field, code, message));
    }
}
