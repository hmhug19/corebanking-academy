package vn.com.coreacademy.learning.email;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.web.util.HtmlUtils;
import vn.com.coreacademy.learning.email.EmailReminderCodes.Kind;
import vn.com.coreacademy.learning.service.LearningActivityService;

/** Nội dung một email nhắc học: tiêu đề, chữ thuần và HTML. Không có điểm thi, không có token trong link. */
record ReminderEmail(String subject, String text, String html) {
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi-VN");
    private static final DateTimeFormatter FULL_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy", VIETNAMESE);
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("dd/MM", VIETNAMESE);
    private static final List<String> WEEKDAYS = List.of("thứ Hai", "thứ Ba", "thứ Tư", "thứ Năm", "thứ Sáu", "thứ Bảy",
        "Chủ nhật");
    private static final int SUBJECT_TITLE_LENGTH = 70;
    /** Còn ít hơn hoặc bằng số bài này thì viết "chỉ còn". */
    private static final int NEARLY_DONE = 3;
    private static final String STILL_OPEN = "bạn vẫn học tiếp được và tiến độ vẫn được giữ.";
    private static final String FONT = "font-family:'Segoe UI',Arial,sans-serif;";

    /**
     * Một khóa trong thư. lessonId và lessonNo là bài học tiếp, null khi chưa bắt đầu hoặc không còn bài nào;
     * requiredLessons đếm như thẻ khóa học trong app.
     */
    record CourseLine(long courseId, String title, Instant dueAt, boolean overdue, boolean started, int requiredLessons,
                      int completedLessons, Long lessonId, Integer lessonNo) {
        CourseLine {
            title = clean(title);
        }

        private int remaining() {
            return requiredLessons - completedLessons;
        }

        private String progress() {
            if (requiredLessons == 0) {
                return null;
            }
            if (!started) {
                return "Chưa bắt đầu, khóa có " + requiredLessons + " bài";
            }
            String done = "Đã xong " + completedLessons + "/" + requiredLessons + " bài";
            return remaining() == 0 ? done + ", còn bước hoàn thành khóa" : done;
        }

        /** Phần còn lại, ví dụ "chỉ còn 3 bài"; null khi chưa bắt đầu hoặc khóa không có bài bắt buộc. */
        private String left() {
            if (requiredLessons == 0 || !started) {
                return null;
            }
            if (remaining() == 0) {
                return "chỉ còn bước hoàn thành khóa";
            }
            return (remaining() <= NEARLY_DONE ? "chỉ còn " : "còn ") + remaining() + " bài";
        }

        private String path() {
            return lessonId == null ? "/course/" + courseId : "/lesson/" + courseId + "/" + lessonId;
        }

        private String action() {
            if (!started) {
                return "Bắt đầu học";
            }
            return lessonNo == null ? "Học tiếp" : "Học tiếp bài " + lessonNo;
        }

        private LocalDate dueDay() {
            return LearningActivityService.localDate(dueAt);
        }

        private String due() {
            return "Hạn " + weekday(dueDay()) + ", " + FULL_DATE.format(dueDay());
        }

        private String shortDue() {
            return weekday(dueDay()) + " " + SHORT_DATE.format(dueDay());
        }
    }

    /** Câu chữ của một thư, trước khi dựng thành chữ thuần và HTML. */
    private record Copy(String subject, String preheader, String intro, String footer, boolean optOut) {
    }

    private record Group(String heading, List<CourseLine> courses) {
    }

    /** courses đã xếp theo thứ tự hiển thị (quá hạn trước, rồi hạn gần nhất); khóa đầu có nút chính. */
    static ReminderEmail compose(String kind, String fullName, List<CourseLine> courses, String webBaseUrl) {
        Copy copy = Kind.MANUAL.equals(kind) ? manual(courses) : automatic(courses);
        String greeting = "Chào " + clean(fullName) + ",";
        List<Group> groups = groups(courses);
        return new ReminderEmail(copy.subject(), text(copy, greeting, groups, webBaseUrl),
            html(copy, greeting, groups, webBaseUrl));
    }

    /** Cùng nội dung, tiêu đề báo là thư thử vì người đọc hộp thư test không phải người được nhắc. */
    ReminderEmail asTrial() {
        return new ReminderEmail("[THỬ] " + subject, text, html);
    }

    private static Copy manual(List<CourseLine> courses) {
        CourseLine first = courses.get(0);
        boolean overdue = first.overdue();
        String subject = "Quản lý nhắc bạn học ";
        String intro = "Quản lý vừa nhắc bạn hoàn thành ";
        if (courses.size() > 1) {
            subject += courses.size() + " khóa học";
            intro += courses.size() + " khóa học dưới đây."
                + (overdue ? " Khóa đã qua hạn vẫn học tiếp được và tiến độ vẫn được giữ." : "");
        } else {
            subject = "Quản lý nhắc bạn học" + (first.started() ? " tiếp: " : ": ") + shortTitle(first);
            intro += "khóa học dưới đây." + (overdue ? " Khóa đã qua hạn, nhưng " + STILL_OPEN : "")
                + sentence("Bạn ", first, " nữa là xong.");
        }
        String preheader = first.left() == null ? "Hạn " + first.shortDue() + "."
            : "Bạn đã xong " + first.completedLessons() + "/" + first.requiredLessons() + " bài, hạn "
                + first.shortDue() + ".";
        return new Copy(subject, preheader, intro,
            "Bạn nhận email này vì quản lý đã bấm nhắc học cho khóa bạn được giao trên CHAN Academy.", false);
    }

    private static Copy automatic(List<CourseLine> courses) {
        CourseLine first = courses.get(0);
        if (first.overdue()) {
            return overdue(courses);
        }
        String footer = "Bạn nhận email này vì được giao khóa học có hạn trên CHAN Academy.";
        String preheader = first.left() == null ? "Hạn " + first.shortDue() + ": " + first.title() + "."
            : "Bạn đã xong " + first.completedLessons() + "/" + first.requiredLessons() + " bài của khóa "
                + first.title() + ".";
        if (courses.size() > 1) {
            return new Copy(courses.size() + " khóa học sắp đến hạn, gần nhất là " + first.shortDue(), preheader,
                "Bạn có " + courses.size() + " khóa học sắp đến hạn." + sentence("Khóa gần nhất ", first, "."), footer,
                true);
        }
        return new Copy("Sắp đến hạn " + first.shortDue() + ": " + shortTitle(first), preheader,
            "Khóa " + first.title() + " sắp đến hạn." + sentence("Bạn ", first, "."), footer, true);
    }

    private static Copy overdue(List<CourseLine> courses) {
        CourseLine first = courses.get(0);
        long count = courses.stream().filter(CourseLine::overdue).count();
        String footer = "CHAN Academy chỉ gửi email quá hạn một lần cho mỗi khóa được giao.";
        if (count > 1) {
            return new Copy(count + " khóa học đã qua hạn, bạn vẫn học tiếp được",
                "Tiến độ của bạn vẫn được giữ.",
                "Bạn có " + count + " khóa học đã qua hạn, nhưng " + STILL_OPEN, footer, true);
        }
        String subject = first.left() == null || first.remaining() == 0
            ? "Bạn vẫn có thể hoàn thành " + shortTitle(first)
            : "Còn " + first.remaining() + " bài để hoàn thành " + shortTitle(first);
        return new Copy(subject, "Khóa đã qua hạn " + first.shortDue() + ", bạn vẫn học tiếp được.",
            "Khóa " + first.title() + " đã qua hạn, nhưng " + STILL_OPEN + sentence("Bạn ", first, "."), footer, true);
    }

    /** Có cả khóa quá hạn lẫn sắp đến hạn mới cần tiêu đề nhóm; một loại thì câu mở đầu đã nói đủ. */
    private static List<Group> groups(List<CourseLine> courses) {
        List<CourseLine> overdue = courses.stream().filter(CourseLine::overdue).toList();
        List<CourseLine> upcoming = courses.stream().filter(course -> !course.overdue()).toList();
        if (overdue.isEmpty() || upcoming.isEmpty()) {
            return List.of(new Group(null, courses));
        }
        return List.of(new Group("Đã qua hạn", overdue), new Group("Sắp đến hạn", upcoming));
    }

    private static String sentence(String subject, CourseLine course, String end) {
        return course.left() == null ? "" : " " + subject + course.left() + end;
    }

    private static String text(Copy copy, String greeting, List<Group> groups, String base) {
        List<String> blocks = new ArrayList<>(List.of(greeting, copy.intro()));
        boolean first = true;
        for (Group group : groups) {
            if (group.heading() != null) {
                blocks.add(group.heading());
            }
            for (CourseLine course : group.courses()) {
                blocks.add("- " + course.title() + "\n"
                    + (course.progress() == null ? "" : "  " + course.progress() + "\n")
                    + "  " + course.due() + "\n"
                    + "  " + (first ? course.action() + ": " : "") + base + course.path());
                first = false;
            }
        }
        blocks.add("--\n" + copy.footer()
            + (copy.optOut() ? " Tắt email nhắc hạn trong Hồ sơ cá nhân: " + base + "/profile" : ""));
        return String.join("\n\n", blocks) + "\n";
    }

    private static String html(Copy copy, String greeting, List<Group> groups, String base) {
        StringBuilder rows = new StringBuilder();
        boolean first = true;
        for (Group group : groups) {
            if (group.heading() != null) {
                rows.append("""
                    <tr><td style="%sfont-size:15px;line-height:22px;font-weight:600;color:#1a1d1c;padding:8px 0;">%s\
                    </td></tr>
                    """.formatted(FONT, escape(group.heading())));
            }
            for (CourseLine course : group.courses()) {
                rows.append(courseRow(course, base));
                if (first) {
                    rows.append(button(course, base));
                }
                first = false;
            }
        }
        String optOut = copy.optOut() ? " <a href=\"" + escape(base) + "/profile\" style=\"color:#006b68;\">"
            + "Tắt email nhắc hạn trong Hồ sơ cá nhân</a>." : "";
        // Bảng 600px và khối [if mso] để Outlook desktop, vốn dựng bằng Word, giữ đúng chiều rộng.
        return """
            <!doctype html>
            <html lang="vi"><head><meta charset="utf-8">\
            <meta name="viewport" content="width=device-width,initial-scale=1"><title>%1$s</title></head>
            <body style="margin:0;padding:0;background:#f5f8f8;">
            <div style="display:none;max-height:0;overflow:hidden;mso-hide:all;">%2$s</div>
            <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" bgcolor="#f5f8f8"><tr>\
            <td align="center" style="padding:24px 12px;">
            <!--[if mso]><table role="presentation" width="600" cellpadding="0" cellspacing="0" border="0"><tr><td>\
            <![endif]-->
            <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" style="max-width:600px;">
            <tr><td style="padding:0 4px 16px;%3$sfont-size:15px;line-height:20px;font-weight:600;color:#006b68;">\
            CHAN Academy</td></tr>
            <tr><td bgcolor="#ffffff" \
            style="background:#ffffff;border:1px solid #e3eae9;border-radius:8px;padding:28px 24px;">
            <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0">
            <tr><td style="%3$sfont-size:16px;line-height:24px;color:#1a1d1c;padding-bottom:20px;">\
            <p style="margin:0 0 12px;">%4$s</p>
            <p style="margin:0 0 12px;">%5$s</p></td></tr>
            %6$s</table></td></tr>
            <tr><td style="padding:16px 4px 0;%3$sfont-size:13px;line-height:20px;color:#5f6b69;">%7$s%8$s</td></tr>
            </table>
            <!--[if mso]></td></tr></table><![endif]-->
            </td></tr></table></body></html>
            """.formatted(escape(copy.subject()), escape(copy.preheader()), FONT, escape(greeting),
            escape(copy.intro()), rows, escape(copy.footer()), optOut);
    }

    private static String courseRow(CourseLine course, String base) {
        String progress = course.progress() == null ? "" : """
            <div style="font-size:15px;line-height:22px;color:#4a5553;padding-top:4px;">%s</div>
            """.formatted(escape(course.progress()));
        return """
            <tr><td style="padding:16px 0;border-top:1px solid #e3eae9;%s">
            <a href="%s" style="font-size:17px;line-height:24px;font-weight:600;color:#1a1d1c;text-decoration:none;">\
            %s</a>
            %s<div style="font-size:15px;line-height:22px;color:#4a5553;">%s</div></td></tr>
            """.formatted(FONT, escape(base + course.path()), escape(course.title()), progress, escape(course.due()));
    }

    private static String button(CourseLine course, String base) {
        return """
            <tr><td style="padding:0 0 20px;"><table role="presentation" cellpadding="0" cellspacing="0" border="0"><tr>\
            <td bgcolor="#006b68" style="border-radius:6px;padding:13px 24px;"><a href="%s" \
            style="%sfont-size:16px;line-height:22px;font-weight:600;color:#ffffff;text-decoration:none;\
            display:inline-block;">%s</a></td></tr></table></td></tr>
            """.formatted(escape(base + course.path()), FONT, escape(course.action()));
    }

    /** Escape chỉ ký tự có nghĩa trong HTML; chữ có dấu giữ nguyên vì thư khai báo UTF-8. */
    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private static String shortTitle(CourseLine course) {
        String title = course.title();
        if (title.codePointCount(0, title.length()) <= SUBJECT_TITLE_LENGTH) {
            return title;
        }
        return title.substring(0, title.offsetByCodePoints(0, SUBJECT_TITLE_LENGTH - 1)).stripTrailing() + "…";
    }

    /** Bỏ xuống dòng, ký tự điều khiển và ký tự định hướng chữ để dữ liệu người dùng không thêm được header hay dòng. */
    private static String clean(String value) {
        return value.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").strip();
    }

    private static String weekday(LocalDate day) {
        return WEEKDAYS.get(day.getDayOfWeek().getValue() - 1);
    }
}
