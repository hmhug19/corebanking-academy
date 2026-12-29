package vn.com.coreacademy.learning.service;

import java.io.IOException;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Bộ mẫu dùng chung với trình soạn văn bản ở frontend (lesson-html.samples.json, hai bản giống nhau): backend không
 * được bỏ gì trong nội dung mà trình soạn tạo ra, nếu không chữ của người soạn mất khi lưu.
 */
class LessonHtmlSamplesTest {

    @TestFactory
    Stream<DynamicTest> keepsWhatTheEditorWrites() throws IOException {
        return samples("stored").flatMap(sample -> Stream.of("stored", "saved").map(field ->
            DynamicTest.dynamicTest(sample.get("name").asText() + " / " + field, () ->
                assertThat(LearningDraftTree.cleanLessonHtml(sample.get(field).asText()))
                    .isEqualTo(sample.get(field).asText()))));
    }

    @TestFactory
    Stream<DynamicTest> removesTheSameThingsAsTheEditor() throws IOException {
        return samples("cleaned").map(sample -> DynamicTest.dynamicTest(sample.get("name").asText(), () -> {
            String result = LearningDraftTree.cleanLessonHtml(sample.get("source").asText());
            assertThat(result == null ? "" : result).isEqualTo(sample.get("result").asText());
        }));
    }

    private static Stream<JsonNode> samples(String group) throws IOException {
        try (var file = LessonHtmlSamplesTest.class.getResourceAsStream("/learning/lesson-html.samples.json")) {
            return StreamSupport.stream(new ObjectMapper().readTree(file).get(group).spliterator(), false);
        }
    }
}
