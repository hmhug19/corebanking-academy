package vn.com.coreacademy.learning.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.learning.dto.RoleplayModel;
import vn.com.coreacademy.learning.dto.RoleplayModel.Decision;
import vn.com.coreacademy.learning.dto.RoleplayModel.Option;
import vn.com.coreacademy.learning.dto.RoleplayModel.Situation;

/**
 * Quy tắc của Kịch bản Nhập vai khi lưu nháp: hình dạng, giới hạn và mã không trùng. Kịch bản viết dở vẫn lưu được.
 * Lỗi trả theo đường dẫn {@code roleplay.decisions[i].options[j].field}.
 */
public final class RoleplayRules {
    public static final int VERSION = 1;
    public static final int MAX_DECISIONS = 30;
    public static final int MAX_OPTIONS = 5;
    public static final int MAX_TEXT_LENGTH = 1_000;
    public static final int MAX_PROMPT_LENGTH = 300;
    public static final int MAX_LABEL_LENGTH = 200;
    public static final int MAX_SITUATION_TITLE_LENGTH = 120;

    /** Control characters except line feed and tab, and the bidi overrides that can reverse a sentence. */
    private static final Pattern FORBIDDEN =
        Pattern.compile("[\\p{Cc}&&[^\\n\\t]]|[\\x{202A}-\\x{202E}\\x{2066}-\\x{2069}]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,20}");
    private static final Pattern KEY = Pattern.compile("[a-z0-9-]{8,40}");
    private static final String INVALID = "INVALID_VALUE";

    private RoleplayRules() {
    }

    /** Kiểm tra và trả bản đã chuẩn hóa: văn bản được cắt khoảng trắng, phần chưa viết thành chuỗi rỗng. */
    public static RoleplayModel validated(RoleplayModel roleplay) {
        if (roleplay.version() == null || roleplay.version() != VERSION) {
            throw BusinessException.validation("roleplay.version", INVALID, "Phiên bản kịch bản không hợp lệ.");
        }
        if (roleplay.key() == null || !KEY.matcher(roleplay.key()).matches()) {
            throw BusinessException.validation("roleplay.key", INVALID,
                "Mã kịch bản gồm 8-40 ký tự a-z, 0-9 hoặc gạch ngang.");
        }
        reference("roleplay.role", roleplay.role(), "Vai");
        String context = text("roleplay.context", roleplay.context(), MAX_TEXT_LENGTH, "Bối cảnh", false);
        List<Decision> decisions = roleplay.decisions() == null ? List.of() : roleplay.decisions();
        if (decisions.size() > MAX_DECISIONS) {
            throw BusinessException.validation("roleplay.decisions", "TOO_MANY",
                "Tối đa " + MAX_DECISIONS + " quyết định.");
        }

        List<Decision> clean = new ArrayList<>(decisions.size());
        Set<String> ids = new HashSet<>();
        Set<String> steps = new HashSet<>();
        for (int i = 0; i < decisions.size(); i++) {
            clean.add(decision("roleplay.decisions[" + i + "]", decisions.get(i), ids, steps));
        }

        return new RoleplayModel(VERSION, roleplay.key(), roleplay.role(), context, clean);
    }

    private static Decision decision(String at, Decision decision, Set<String> ids, Set<String> steps) {
        if (decision == null) {
            throw BusinessException.validation(at, "REQUIRED", "Thiếu quyết định.");
        }
        id(at, decision.id(), ids, "Mã quyết định");
        if (decision.step() == null || !ID.matcher(decision.step()).matches()) {
            throw BusinessException.validation(at + ".step", INVALID, "Quyết định phải gắn với một bước chuyển.");
        }
        if (!steps.add(decision.step())) {
            throw BusinessException.validation(at + ".step", "DUPLICATE", "Mỗi bước chuyển có tối đa một quyết định.");
        }
        Situation situation = decision.situation() == null ? null : new Situation(
            text(at + ".situation.title", decision.situation().title(), MAX_SITUATION_TITLE_LENGTH, "Tên tình huống",
                true),
            text(at + ".situation.text", decision.situation().text(), MAX_TEXT_LENGTH, "Nội dung tình huống", false));
        String prompt = text(at + ".prompt", decision.prompt(), MAX_PROMPT_LENGTH, "Câu hỏi", true);

        List<Option> options = decision.options() == null ? List.of() : decision.options();
        if (options.size() > MAX_OPTIONS) {
            throw BusinessException.validation(at + ".options", "TOO_MANY",
                "Mỗi quyết định có tối đa " + MAX_OPTIONS + " lựa chọn.");
        }
        List<Option> clean = new ArrayList<>(options.size());
        Set<String> optionIds = new HashSet<>();
        for (int i = 0; i < options.size(); i++) {
            clean.add(option(at + ".options[" + i + "]", options.get(i), optionIds));
        }
        if (clean.stream().filter(Option::right).count() > 1) {
            throw BusinessException.validation(at + ".options", INVALID, "Mỗi quyết định chỉ có một đáp án đúng.");
        }

        return new Decision(decision.id(), decision.step(), situation, prompt, clean);
    }

    private static Option option(String at, Option option, Set<String> ids) {
        if (option == null) {
            throw BusinessException.validation(at, "REQUIRED", "Thiếu lựa chọn.");
        }
        id(at, option.id(), ids, "Mã lựa chọn");
        reference(at + ".target", option.target(), "Nơi nhận");

        return new Option(option.id(), text(at + ".label", option.label(), MAX_LABEL_LENGTH, "Lựa chọn", true),
            option.target(), Boolean.TRUE.equals(option.right()),
            text(at + ".consequence", option.consequence(), MAX_TEXT_LENGTH, "Hậu quả", false),
            text(at + ".why", option.why(), MAX_TEXT_LENGTH, "Giải thích", false));
    }

    private static void id(String at, String id, Set<String> seen, String label) {
        if (id == null || !ID.matcher(id).matches()) {
            throw BusinessException.validation(at + ".id", INVALID,
                label + " gồm 1-20 ký tự a-z, 0-9, gạch ngang hoặc gạch dưới.");
        }
        if (!seen.add(id)) {
            throw BusinessException.validation(at + ".id", "DUPLICATE", label + " bị trùng.");
        }
    }

    /** Tham chiếu tới Đối tượng chỉ cần đúng dạng: đối tượng đã xóa vẫn lưu nháp được. */
    private static void reference(String field, String id, String label) {
        if (id != null && !ID.matcher(id).matches()) {
            throw BusinessException.validation(field, INVALID, label + " phải là một đối tượng của luồng.");
        }
    }

    private static String text(String field, String value, int max, String label, boolean singleLine) {
        String clean = value == null ? "" : value.strip();
        if (singleLine) {
            clean = WHITESPACE.matcher(clean).replaceAll(" ");
        }
        if (FORBIDDEN.matcher(clean).find()) {
            throw BusinessException.validation(field, INVALID, label + " chứa ký tự không hợp lệ.");
        }
        if (clean.length() > max) {
            throw BusinessException.validation(field, "TOO_LONG", label + " tối đa " + max + " ký tự.");
        }
        return clean;
    }
}
