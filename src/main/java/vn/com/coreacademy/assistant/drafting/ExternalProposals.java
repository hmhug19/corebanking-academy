package vn.com.coreacademy.assistant.drafting;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import vn.com.coreacademy.assistant.course.GenerationSchemas;
import vn.com.coreacademy.assistant.course.GenerationStepRunner.GenerationException;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.Candidate;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.Choice;

/**
 * Turns what a Trợ lý ngoài answered for a step, already checked against {@link GenerationSchemas}, into the proposal
 * the page shows. Ids are kept only when they are in the lists the author may pick from, and the course code is made
 * here, never by the model. Nothing here is logged.
 */
final class ExternalProposals {
    /** A step's proposal and the lines that tell the author what to check. */
    record Proposal(JsonNode proposal, List<String> notes) {
    }

    static final String NO_PROGRAMME = "Chưa chọn được chương trình đào tạo phù hợp; hãy chọn trong danh sách.";
    static final String NO_MODULE = "Chưa chọn được phân hệ nghiệp vụ; hãy chọn trong danh sách nếu cần.";
    static final String NO_AUDIENCE = "Chưa chọn được đối tượng giao học phù hợp; hãy chọn ở bước Đối tượng & xuất "
        + "bản nếu cần.";
    static final String NOTHING_ASSIGNED = "Trợ lý không giao, không chia sẻ và không xuất bản khóa học; bạn tự làm "
        + "khi đã sẵn sàng.";
    static final String PUBLISHABLE = "Kiểm tra trước khi xuất bản: không còn mục bắt buộc nào chưa đạt.";
    static final String NO_COMPETENCY = "Chưa chọn được năng lực cho câu hỏi; hãy chọn trong danh sách trước khi chốt.";
    /** At most this many programmes, modules, competencies or units are listed and accepted. */
    static final int CANDIDATES = 100;
    private static final int CODE_TRIES = 20;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Map<String, String> LABELS = Map.of("title", "tên khóa học", "summary", "mô tả ngắn",
        "objectives", "mục tiêu đầu ra", "level", "mức độ", "defaultRequirement", "loại khóa học");

    private ExternalProposals() {
    }

    /**
     * The proposal the author sees. A programme outside the list, or a module outside the list or of another field than
     * the programme, is dropped and named in the notes.
     */
    static Proposal checkedBasics(JsonNode answer, List<Candidate> programmes, List<Candidate> modules, String code) {
        Set<String> unsure = new LinkedHashSet<>();
        answer.path("unsure").forEach(field -> unsure.add(field.asText()));

        Map<Long, Candidate> programmeById = byId(programmes);
        Map<Long, Candidate> moduleById = byId(modules);
        Candidate programme = id(answer, "programId").map(programmeById::get).orElse(null);
        Candidate module = id(answer, "moduleId").map(moduleById::get)
            .filter(found -> programme != null && found.fieldId() == programme.fieldId()).orElse(null);
        if (programme == null) {
            unsure.add("programId");
        }
        if (module == null) {
            unsure.add("moduleId");
        }

        ObjectNode proposal = JsonNodeFactory.instance.objectNode();
        proposal.put("title", answer.path("title").asText().strip());
        proposal.put("summary", answer.path("summary").asText().strip());
        var objectives = proposal.putArray("objectives");
        answer.path("objectives").forEach(objective -> objectives.add(objective.asText().strip()));
        proposal.put("level", answer.path("level").asText());
        proposal.put("defaultRequirement", answer.path("defaultRequirement").asText());
        if (programme == null) {
            proposal.putNull("programId");
        } else {
            proposal.put("programId", programme.id());
        }
        if (module == null) {
            proposal.putNull("moduleId");
        } else {
            proposal.put("moduleId", module.id());
        }
        proposal.put("code", code);
        var unsureList = proposal.putArray("unsure");
        GenerationSchemas.BASICS_FIELDS.stream().filter(unsure::contains).forEach(unsureList::add);

        List<String> notes = new ArrayList<>();
        if (programme == null) {
            notes.add(NO_PROGRAMME);
        }
        if (module == null) {
            notes.add(NO_MODULE);
        }
        List<String> check = GenerationSchemas.BASICS_FIELDS.stream().filter(unsure::contains)
            .filter(LABELS::containsKey).map(LABELS::get).toList();
        if (!check.isEmpty()) {
            notes.add("Hãy kiểm tra lại " + String.join(", ", check) + ".");
        }

        return new Proposal(proposal, List.copyOf(notes));
    }

    /** The proposal the author sees: the model's outline with each section key replaced by the section's title. */
    static Proposal checkedOutline(JsonNode answer, Map<String, String> sections) {
        ObjectNode proposal = JsonNodeFactory.instance.objectNode();
        var chapters = proposal.putArray("chapters");
        int lessons = 0;
        for (JsonNode chapter : answer.path("chapters")) {
            ObjectNode outChapter = chapters.addObject();
            outChapter.put("title", chapter.path("title").asText().strip());
            var outLessons = outChapter.putArray("lessons");
            for (JsonNode lesson : chapter.path("lessons")) {
                lessons++;
                outLessons.addObject()
                    .put("title", lesson.path("title").asText().strip())
                    .put("description", lesson.path("description").asText().strip())
                    .put("sourceSection", sections.get(lesson.path("section").asText().strip()));
            }
        }
        String note = "Đã đề xuất " + chapters.size() + " chương, " + lessons + " bài; nội dung từng bài để trống.";

        return new Proposal(proposal, List.of(note));
    }

    /**
     * The proposal the author sees: points, the competency when it is in the list (else null and a note), and the
     * questions with each section key replaced by the section's title.
     */
    static Proposal checkedRules(JsonNode answer, Map<String, String> sections, List<Choice> competencies) {
        Set<Long> known = competencies.stream().map(Choice::id).collect(Collectors.toSet());
        Long competency = id(answer, "competencyId").filter(known::contains).orElse(null);

        ObjectNode proposal = JsonNodeFactory.instance.objectNode();
        int points = answer.path("rewardPoints").asInt();
        proposal.put("rewardPoints", points);
        if (competency == null) {
            proposal.putNull("competencyId");
        } else {
            proposal.put("competencyId", competency);
        }
        var questions = proposal.putArray("questions");
        for (JsonNode question : answer.path("questions")) {
            ObjectNode out = questions.addObject();
            out.put("type", question.path("type").asText());
            out.put("content", question.path("content").asText().strip());
            String explanation = question.path("explanation").asText("").strip();
            if (explanation.isEmpty()) {
                out.putNull("explanation");
            } else {
                out.put("explanation", explanation);
            }
            out.put("difficulty", question.path("difficulty").asText());
            var options = out.putArray("options");
            question.path("options").forEach(option -> options.addObject()
                .put("content", option.path("content").asText().strip())
                .put("correct", option.path("correct").asBoolean()));
            out.put("sourceSection", sections.get(question.path("section").asText().strip()));
        }

        List<String> notes = new ArrayList<>();
        notes.add("Đã đề xuất " + questions.size() + " câu hỏi nháp và " + points + " điểm thưởng; câu hỏi chỉ vào "
            + "ngân hàng khi bạn chốt bước này.");
        if (competency == null) {
            notes.add(NO_COMPETENCY);
        }

        return new Proposal(proposal, List.copyOf(notes));
    }

    /** The key a step 4 proposal names a target by: {@code o} + unit id, or {@code t} + team id. */
    static String targetKey(DraftingTargets.Target target) {
        return ("org".equals(target.targetType()) ? "o" : "t") + target.id();
    }

    /**
     * The proposal the author sees: each target the model named that is in the list, once, as the page's assign row
     * takes it ({@code TargetPick}); "include the units below" only where the author may assign to all of them.
     */
    static Proposal checkedAudience(JsonNode answer, List<DraftingTargets.Target> assignable, List<String> blockers) {
        Map<String, DraftingTargets.Target> byKey = new LinkedHashMap<>();
        assignable.forEach(target -> byKey.put(targetKey(target), target));
        Set<String> seen = new LinkedHashSet<>();
        ObjectNode proposal = JsonNodeFactory.instance.objectNode();
        var picks = proposal.putArray("targets");
        List<String> names = new ArrayList<>();
        for (JsonNode item : answer) {
            String key = item.path("key").asText().strip();
            DraftingTargets.Target target = byKey.get(key);
            if (target == null || !seen.add(key)) {
                continue;
            }
            ObjectNode pick = picks.addObject().put("targetType", target.targetType());
            if ("org".equals(target.targetType())) {
                pick.put("orgId", target.id());
            } else {
                pick.put("teamId", target.id());
            }
            pick.put("includeDescendants", target.withDescendants() && item.path("includeDescendants").asBoolean());
            pick.put("label", target.name());
            names.add(target.name());
        }
        var blockerList = proposal.putArray("publishBlockers");
        blockers.forEach(blockerList::add);

        List<String> notes = new ArrayList<>();
        notes.add(names.isEmpty() ? NO_AUDIENCE : "Đề xuất giao cho: " + String.join(", ", names) + ".");
        notes.add(blockers.isEmpty() ? PUBLISHABLE
            : "Trước khi xuất bản còn: " + String.join("; ", blockers) + ".");
        notes.add(NOTHING_ASSIGNED);

        return new Proposal(proposal, List.copyOf(notes));
    }

    /** A course code nobody uses now ({@code AI-} and 8 characters). */
    static String freeCode(CourseDraftingRepository drafting) {
        for (int i = 0; i < CODE_TRIES; i++) {
            String code = newCode();
            if (!drafting.codeTaken(code)) {
                return code;
            }
        }
        throw new GenerationException("Không tạo được mã khóa học. Hãy thử lại.");
    }

    private static String newCode() {
        StringBuilder code = new StringBuilder("AI-");
        for (int i = 0; i < 8; i++) {
            code.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }

        return code.toString();
    }

    private static Optional<Long> id(JsonNode answer, String field) {
        JsonNode value = answer.path(field);
        return value.isIntegralNumber() ? Optional.of(value.asLong()) : Optional.empty();
    }

    private static Map<Long, Candidate> byId(List<Candidate> candidates) {
        return candidates.stream().collect(Collectors.toMap(Candidate::id, Function.identity(), (a, b) -> a));
    }
}
