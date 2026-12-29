package vn.com.coreacademy.assistant.drafting;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.Candidate;
import vn.com.coreacademy.assistant.drafting.CourseDraftingRepository.Choice;
import vn.com.coreacademy.assistant.drafting.DraftingTargets.Target;
import vn.com.coreacademy.assistant.drafting.ExternalProposals.Proposal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What of a Trợ lý ngoài's answer is kept, what is dropped, and what the notes tell the author. */
class ExternalProposalsTest {
    private static final Map<String, String> SECTIONS = Map.of("s1", "Điều kiện mở tài khoản", "s2",
        "Hồ sơ và giấy tờ");
    private static final List<Candidate> PROGRAMMES = List.of(new Candidate(12, "Bán lẻ", 3),
        new Candidate(13, "Kho quỹ", 4));
    private static final List<Candidate> MODULES = List.of(new Candidate(34, "Tiền gửi", 3),
        new Candidate(35, "Ngân quỹ", 4));
    private static final List<Choice> COMPETENCIES = List.of(new Choice(4, "Giao dịch quầy"),
        new Choice(5, "Kho quỹ"));
    private static final List<Target> UNITS = List.of(new Target("org", 1, "Chi nhánh Hà Nội", true),
        new Target("org", 2, "Phòng giao dịch Ba Đình", false), new Target("team", 5, "Tổ giao dịch viên", false));

    private final ObjectMapper json = new ObjectMapper();

    private JsonNode tree(String text) {
        try {
            return json.readTree(text);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Proposal basics(String ids) {
        return ExternalProposals.checkedBasics(tree("""
            {"title":"Mở tài khoản thanh toán","summary":"Quy trình mở tài khoản.","objectives":["Thực hiện được"],
             "level":"basic","defaultRequirement":"mandatory",%s"unsure":["summary"]}
            """.formatted(ids)), PROGRAMMES, MODULES, "AI-TESTCODE");
    }

    @Test
    void aProposalWithIdsFromTheListsKeepsThemAndTheServersCode() {
        Proposal result = basics("\"programId\":12,\"moduleId\":34,");

        JsonNode proposal = result.proposal();
        assertThat(proposal.path("title").asText()).isEqualTo("Mở tài khoản thanh toán");
        assertThat(proposal.path("programId").asLong()).isEqualTo(12);
        assertThat(proposal.path("moduleId").asLong()).isEqualTo(34);
        assertThat(proposal.path("level").asText()).isEqualTo("basic");
        assertThat(proposal.path("defaultRequirement").asText()).isEqualTo("mandatory");
        assertThat(proposal.path("code").asText()).isEqualTo("AI-TESTCODE");
        assertThat(proposal.path("unsure")).extracting(JsonNode::asText).containsExactly("summary");
        assertThat(result.notes()).containsExactly("Hãy kiểm tra lại mô tả ngắn.");
    }

    @Test
    void idsOutsideTheListsAreDroppedAndNamedInTheNotes() {
        Proposal result = basics("\"programId\":999,\"moduleId\":34,");

        assertThat(result.proposal().path("programId").isNull()).isTrue();
        // a module without a kept programme is dropped too: the course refuses a module alone
        assertThat(result.proposal().path("moduleId").isNull()).isTrue();
        assertThat(result.proposal().path("unsure")).extracting(JsonNode::asText)
            .containsExactly("summary", "programId", "moduleId");
        assertThat(result.notes()).contains(ExternalProposals.NO_PROGRAMME, ExternalProposals.NO_MODULE);
    }

    @Test
    void aModuleOfAnotherFieldThanTheProgrammeIsDropped() {
        Proposal result = basics("\"programId\":12,\"moduleId\":35,");

        assertThat(result.proposal().path("programId").asLong()).isEqualTo(12);
        assertThat(result.proposal().path("moduleId").isNull()).isTrue();
        assertThat(result.notes()).containsExactly(ExternalProposals.NO_MODULE, "Hãy kiểm tra lại mô tả ngắn.");
    }

    @Test
    void aTakenCodeIsReplacedByOneNobodyUses() {
        CourseDraftingRepository drafting = mock(CourseDraftingRepository.class);
        when(drafting.codeTaken(anyString())).thenReturn(true, true, false);

        String code = ExternalProposals.freeCode(drafting);

        ArgumentCaptor<String> tried = ArgumentCaptor.forClass(String.class);
        verify(drafting, times(3)).codeTaken(tried.capture());
        assertThat(code).matches("AI-[A-Z2-9]{8}").isEqualTo(tried.getAllValues().get(2));
    }

    @Test
    void theOutlineNamesEachLessonsSourceSectionAndHasNoLessonContent() {
        Proposal result = ExternalProposals.checkedOutline(tree("""
            {"chapters":[{"title":"Chuẩn bị","lessons":[
              {"title":"Điều kiện","description":"Ai được mở tài khoản.","section":"s1","blocks":[{"body":"x"}]},
              {"title":"Hồ sơ","description":"Giấy tờ khách hàng nộp.","section":"s2"}]}]}
            """), SECTIONS);

        JsonNode chapter = result.proposal().path("chapters").get(0);
        assertThat(chapter.path("title").asText()).isEqualTo("Chuẩn bị");
        JsonNode first = chapter.path("lessons").get(0);
        assertThat(first.path("title").asText()).isEqualTo("Điều kiện");
        assertThat(first.path("description").asText()).isEqualTo("Ai được mở tài khoản.");
        assertThat(first.path("sourceSection").asText()).isEqualTo("Điều kiện mở tài khoản");
        assertThat(chapter.path("lessons").get(1).path("sourceSection").asText()).isEqualTo("Hồ sơ và giấy tờ");
        assertThat(result.proposal().toString()).doesNotContain("blocks").doesNotContain("\"section\"");
        assertThat(result.notes()).containsExactly("Đã đề xuất 1 chương, 2 bài; nội dung từng bài để trống.");
    }

    private Proposal rules(String competency) {
        return ExternalProposals.checkedRules(tree("""
            {"rewardPoints":30,%s"questions":[
              {"type":"SINGLE","content":"Ai được mở tài khoản?","explanation":"Theo điều kiện.","difficulty":"EASY",
               "section":"s1","options":[{"content":"Cá nhân đủ 15 tuổi","correct":true},
                                         {"content":"Ai cũng được","correct":false}]},
              {"type":"MULTIPLE","content":"Hồ sơ gồm?","difficulty":"MEDIUM","section":"s2",
               "options":[{"content":"Giấy đề nghị","correct":true},{"content":"Căn cước","correct":true},
                          {"content":"Sổ hộ khẩu","correct":false}]}]}
            """.formatted(competency)), SECTIONS, COMPETENCIES);
    }

    @Test
    void theRulesKeepACompetencyFromTheListAndNameEachQuestionsSourceSection() {
        Proposal result = rules("\"competencyId\":4,");

        JsonNode proposal = result.proposal();
        assertThat(proposal.path("rewardPoints").asInt()).isEqualTo(30);
        assertThat(proposal.path("competencyId").asLong()).isEqualTo(4);
        JsonNode first = proposal.path("questions").get(0);
        assertThat(first.path("type").asText()).isEqualTo("SINGLE");
        assertThat(first.path("content").asText()).isEqualTo("Ai được mở tài khoản?");
        assertThat(first.path("explanation").asText()).isEqualTo("Theo điều kiện.");
        assertThat(first.path("difficulty").asText()).isEqualTo("EASY");
        assertThat(first.path("options")).hasSize(2);
        assertThat(first.path("sourceSection").asText()).isEqualTo("Điều kiện mở tài khoản");
        JsonNode second = proposal.path("questions").get(1);
        assertThat(second.path("explanation").isNull()).isTrue();
        assertThat(second.path("sourceSection").asText()).isEqualTo("Hồ sơ và giấy tờ");
        assertThat(proposal.toString()).doesNotContain("\"section\"");
        assertThat(result.notes()).containsExactly("Đã đề xuất 2 câu hỏi nháp và 30 điểm thưởng; câu hỏi chỉ vào "
            + "ngân hàng khi bạn chốt bước này.");
    }

    @Test
    void anUnknownOrMissingCompetencyStaysEmptyWithANote() {
        for (String competency : List.of("\"competencyId\":999,", "")) {
            Proposal result = rules(competency);

            assertThat(result.proposal().has("competencyId")).isTrue();
            assertThat(result.proposal().path("competencyId").isNull()).isTrue();
            assertThat(result.notes()).contains(ExternalProposals.NO_COMPETENCY);
        }
    }

    @Test
    void theAudienceKeepsOnlyUnitsTheAuthorMayAssignAsPageRowsWithThePublishBlockers() {
        Proposal result = ExternalProposals.checkedAudience(tree("""
            [{"key":"t5"},{"key":"o1","includeDescendants":true},{"key":"o2","includeDescendants":true},
             {"key":"o999"},{"key":"t5"}]
            """), UNITS, List.of(DraftingPublishCheck.LESSONS_COMPLETE, "3 bài chưa có nội dung"));

        JsonNode picks = result.proposal().path("targets");
        // o999 is not a unit the author may assign: dropped; the second t5 is the same pick
        assertThat(picks).hasSize(3);
        assertThat(picks.get(0).path("targetType").asText()).isEqualTo("team");
        assertThat(picks.get(0).path("teamId").asLong()).isEqualTo(5);
        assertThat(picks.get(0).has("orgId")).isFalse();
        assertThat(picks.get(0).path("label").asText()).isEqualTo("Tổ giao dịch viên");
        assertThat(picks.get(1).path("orgId").asLong()).isEqualTo(1);
        assertThat(picks.get(1).path("includeDescendants").asBoolean()).isTrue();
        // the author may not assign every unit below unit 2: the flag is dropped, the unit kept
        assertThat(picks.get(2).path("orgId").asLong()).isEqualTo(2);
        assertThat(picks.get(2).path("includeDescendants").asBoolean()).isFalse();
        assertThat(result.proposal().path("publishBlockers")).extracting(JsonNode::asText)
            .containsExactly(DraftingPublishCheck.LESSONS_COMPLETE, "3 bài chưa có nội dung");
        assertThat(result.notes()).containsExactly(
            "Đề xuất giao cho: Tổ giao dịch viên, Chi nhánh Hà Nội, Phòng giao dịch Ba Đình.",
            "Trước khi xuất bản còn: " + DraftingPublishCheck.LESSONS_COMPLETE + "; 3 bài chưa có nội dung.",
            ExternalProposals.NOTHING_ASSIGNED);
    }

    @Test
    void noFittingUnitLeavesTheAudienceEmptyWithANote() {
        Proposal result = ExternalProposals.checkedAudience(tree("[{\"key\":\"o999\"}]"), UNITS, List.of());

        assertThat(result.proposal().path("targets")).isEmpty();
        assertThat(result.proposal().path("publishBlockers")).isEmpty();
        assertThat(result.notes()).containsExactly(ExternalProposals.NO_AUDIENCE, ExternalProposals.PUBLISHABLE,
            ExternalProposals.NOTHING_ASSIGNED);
    }
}
