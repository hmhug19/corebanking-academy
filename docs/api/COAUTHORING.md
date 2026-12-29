# Đồng biên soạn khóa học

Module `coauthoring`. Nhiều người mở cùng một bản nháp, thấy nhau và thấy ngay phần người khác vừa lưu. Lưu từng phần
(bài, cấu trúc, đề thi) và cách từ chối theo version nằm ở [LEARNING.md](LEARNING.md) và [ASSESSMENT.md](ASSESSMENT.md);
kênh ở đây báo "có thay đổi", nội dung đọc lại qua API thường. Riêng chữ của khối `text` có thể
[gõ chung](#gõ-chung-một-văn-bản) ngay trên kênh. Không có kênh thì trình soạn vẫn dùng được.

## Vé và kết nối

- `POST /api/v1/courses/{courseId}/revisions/{revisionId}/editing/tickets`: cần JWT và quyền soạn khóa; trả
  `BaseResponse<{ticket,expiresAt}>`. Vé có hạn 20 giây, dùng một lần, trên instance nào cũng được. DB chỉ giữ SHA-256.
  Lỗi: `LEARNING-CONFLICT` (không phải bản nháp đang mở), `CORE-ACCESS_DENIED` (403),
  `CORE-TOO_MANY_REQUESTS` (đã có 20 người khác, hoặc một người giữ 10 vé chưa dùng).
- `GET /api/v1/courses/editing/socket?ticket=…`: HTTP Upgrade. Vé sai, hết hạn hoặc đã dùng: 401. Origin phải nằm trong
  `app.cors.origins`. Không đưa JWT vào URL và không ghi query vào access log.

## Tin trên kênh

JSON, không bọc `BaseResponse`. Một tin từ trang tối đa 4 KB (riêng `edit` tới 512 KB thay đổi), tối đa 20 tin mỗi giây.

| Hướng | `t` | Nội dung |
|---|---|---|
| Trang → server | `at` | `{lesson}`: ID bài đang mở, `null` khi không mở bài nào |
| Server → trang | `hello` | `{version}`: `revision.rowVersion` lúc này. Mới hơn bản trang đang có thì đọc lại khóa |
| Server → trang | `people` | `{people:[{name,me,lessons}]}`: mỗi người một dòng, các tab gộp lại |
| Server → trang | `marks` | `{marks:[{block,lesson,name,me}]}`: mọi khối Mô phỏng luồng đang có người sửa |
| Server → trang | `saved` | `{version}`: vừa có người lưu, kể cả chính người nhận |
| Server → trang | `reload` | Instance có thể đã lỡ tin: đọc lại khóa |
| Server → trang | `beat` | Mỗi 15 giây. Trang không nghe gì trong 45 giây thì nên nối lại |

Trang phải bỏ qua `t` chưa biết để backend mới hơn không làm hỏng trang cũ.

| Mã đóng | Nghĩa | Trang làm gì |
|---|---|---|
| 4401 | Phiên đăng nhập đã kết thúc | Xin vé mới; API trả 401 thì đăng nhập lại |
| 4403 | Không còn quyền soạn | Dừng, giữ nội dung để sao chép |
| 4409 | Bản nháp đã xuất bản hoặc bị xóa | Đọc lại khóa |
| 1008 | Gửi quá nhanh | Nối lại, chờ lâu dần |
| Khác | Mất mạng, instance khởi động lại | Nối lại với vé mới, chờ lâu dần |

Phiên và quyền được kiểm tra khi nối và lại mỗi 15 giây; với `edit` thì ở từng thay đổi.

## Gõ chung một văn bản

Tắt theo mặc định; bật bằng `COAUTHORING_LIVE_TEXT=true`. Khi bật, khối `text` của bản nháp có một văn bản Yjs mà nhiều
người gõ cùng lúc. Server cất các thay đổi theo thứ tự và chuyển cho trang khác, **không đọc được** nội dung Yjs; HTML mà
người học đọc do trang tạo và server làm sạch như mọi HTML khác. `documentId` đổi mỗi lần văn bản được tạo lại: thay đổi
của văn bản cũ không bao giờ trộn vào văn bản mới.

- `GET …/revisions/{revisionId}/blocks/{blockId}/text`: `{live, document, body, bodyFormat, blockVersion}`. `live=false`:
  đang tắt (hoặc AI kiểu cũ còn viết vào khóa), lưu theo bài. Có `document` thì dùng nó; chưa có thì tạo từ `body`.
  `document` là `{documentId, schemaVersion, number, htmlNumber, problem, state, changes}`; `state`, `changes` là base64.
- `POST …/text` body `{schemaVersion, blockVersion, state}`: tạo văn bản. Hai trang cùng tạo thì cả hai nhận bản tạo trước.
  Khối đã đổi so với `blockVersion`: `LEARNING-CONFLICT`, đọc lại rồi tạo lại.
- `PUT …/text/html` body `{schemaVersion, number, html, state?}`: HTML của văn bản tới thay đổi `number`. Số cũ hơn số đã
  lưu bị bỏ qua. Trả `{htmlNumber, problem}`; `problem` là `long` (quá 100.000 ký tự), `images` (quá nhiều ảnh) hoặc null.
  `state` (tùy chọn) thay cho các thay đổi tới `number`. Không đổi `lesson.rowVersion` hay `revision.rowVersion`.

| Hướng | `t` | Nội dung |
|---|---|---|
| Trang → server | `text` | `{block, from}`: theo dõi một văn bản, đã có tới số `from` |
| Trang → server | `close` | `{block}`: thôi theo dõi |
| Trang → server | `edit` | `{block, document, schema, seq, change}`: một thay đổi. Gửi lại sau khi mất mạng là an toàn |
| Trang → server | `cursor` | `{block, cursor}`: vị trí con trỏ, tối đa 1.000 ký tự; rỗng là rời đi |
| Server → trang | `text` | `{block, document, schema, number, html, problem?, state?, changes}`, hoặc `{block, gone:true}` |
| Server → trang | `stored` | `{block, seq, number}`: đã ghi vào DB |
| Server → trang | `refused` | `{block, seq, reason}`: `off`, `gone`, `stopped` (đang xuất bản, gửi lại sau), `schema` (tải lại trang), `size` |
| Server → trang | `cursor` | `{block, from, name, cursor}`: tên do server đặt |
| Server → trang | `published` | `{name, me}`: ai vừa xuất bản, ngay trước mã đóng 4409 |

Một văn bản tối đa 2 MB thay đổi. Ghi thay đổi không dùng khóa ghi chung nên không chặn tiến độ của người học.

**Các cách lưu khác khi có văn bản gõ chung.** PUT `…/lessons/{lessonId}` nhận `keepText: true` ở khối `text` mà trang
không sửa: server giữ chữ đang lưu. Không có `keepText` mà chữ khác bản đang lưu thì trả `LEARNING-CONFLICT` và không ghi
gì. PUT cả bản nháp trả `LEARNING-CONFLICT`. Khi cờ tắt, lần lưu theo bài bỏ văn bản gõ chung của bài đó.

**Xuất bản.**

- `POST …/revisions/{revisionId}/publish/prepare` (quản lý khóa): ngừng nhận thay đổi tối đa 25 giây, trả
  `{stopsUntil, late:[{blockId, lessonId, lessonTitle, number, problem}]}`. Trang lưu HTML của các văn bản trong `late` rồi
  xuất bản. Người khác đang xuất bản: `LEARNING-CONFLICT`.
- `DELETE …/publish/prepare`: cho gõ tiếp. Trang của người xuất bản mất kết nối thì tự mở lại trong 30 giây.
- Xuất bản khi còn văn bản chưa lưu xong: `LEARNING-TEXT_NOT_SAVED`, `errors` nêu tên bài, không gì được xuất bản.
- Xuất bản xong thì văn bản gõ chung của bản nháp bị xóa; HTML đã lưu là nội dung xuất bản.

## Dấu "Đang sửa" của Mô phỏng luồng

Mỗi lúc một người sửa một khối `flow` (cùng Kịch bản của nó); người khác chỉ xem khối đó, các khối khác của bài vẫn sửa
được. Dấu chỉ để đỡ làm trùng: lưu bài **không** hỏi tới dấu, `lesson.rowVersion` mới bảo vệ dữ liệu. Nhận và gia hạn
không dùng khóa ghi chung.

- `POST /api/v1/courses/{courseId}/revisions/{revisionId}/blocks/{blockId}/editing` body `{takeOver}`: nhận, gia hạn
  (mỗi phút, kể cả tab ẩn) hoặc tiếp quản. Trả `{mine, name, expiresAt, canTakeOver}`; `mine=false` là người khác đang
  sửa, không phải lỗi. Không gia hạn trong 3 phút thì dấu tự hết. `takeOver=true` chỉ dành cho người quản lý khóa (403
  với người cùng soạn); người giữ trước thấy tên người mới ở tin `marks` và ở lần gia hạn sau.
- `DELETE` cùng đường dẫn: trả dấu của chính mình; dấu của người khác không đổi.
- Khối không thuộc bản nháp hoặc không phải `flow`: `LEARNING-NOT_FOUND`.

## Người cùng soạn

Người quản lý khóa mời giảng viên hoặc quản trị đang hoạt động của **chính đơn vị sở hữu khóa**, từ Nhóm bất kỳ. Không cần
chấp nhận. Lời mời hết tác dụng ngay khi người đó mất vai trò, bị khóa hoặc chuyển đơn vị.

- `GET /api/v1/courses/{courseId}/collaborators`: `[{userId, fullName, teamName, me, active, invitedAt}]`.
- `GET …/collaborators/candidates?q=`: tối đa 20 `{userId, fullName, teamName}`; chỉ người quản lý khóa.
- `POST …/collaborators` body `{userId}`: trả danh sách mới; người không mời được trả `LEARNING-INVALID_REFERENCE`.
- `DELETE …/collaborators/{userId}`: gỡ, hoặc tự rời khi là chính mình. Phần đã lưu vẫn còn; lần lưu sau bị từ chối
  ngay, kênh trực tiếp đóng trong vòng một phút.

| Việc | Quản lý khóa | Người cùng soạn |
|---|---|---|
| Đọc bản nháp, sửa bài, chương, thứ tự; mở bản nháp mới | Có | Có |
| Đề của một bài (PUT `…/exam` có `lessonId`), đọc câu hỏi của chương trình cho khóa này | Có | Có |
| Tệp, SCORM đang dùng trong khóa; tải tệp mới lên | Có | Có |
| Thông tin khóa, điều kiện hoàn thành, bài thi cuối | Có | Chỉ đọc; đổi thì 403 |
| Lưu cả bản nháp bằng PUT cũ, tạo câu hỏi, sửa đề ngoài bài | Có | 403 |
| Xuất bản, giao, chia sẻ, tạm dừng, nhân bản, kết quả, báo cáo, mời, gỡ | Có | 403 |

Quyền này nằm ở `LearningAccessPolicy.requireWrite`, tách khỏi `requireManage`. Audit:
`LEARNING_COLLABORATOR_INVITED`, `LEARNING_COLLABORATOR_REMOVED`, `LEARNING_COLLABORATOR_LEFT`.

## Vận hành

- Chạy `2026-12-30-editing-channel.sql`, `2026-12-31-block-marks.sql`, `2027-01-02-course-collaborators.sql` và
  `2027-01-04-live-text.sql` trong `docs/sql/upgrade/` trước khi triển khai backend; backend trước, frontend sau.
- Proxy phải chuyển tiếp WebSocket ở `/api/v1/courses/editing/socket` và tắt access log cho đường này; mẫu ở
  `deploy/nginx/core-academy.conf.example`. Chưa mở đường này thì trang chỉ báo "Không có kết nối trực tiếp".
- Mỗi instance giữ thêm **một** kết nối PostgreSQL ngoài pool để `LISTEN` (tên `coreacademy-editing`). Kết nối này phải
  tới thẳng PostgreSQL: pooler chế độ transaction (ví dụ PgBouncer `pool_mode=transaction`) không giữ được `LISTEN`.
- Cấu hình: `COAUTHORING_TICKET_TTL` (20s), `COAUTHORING_CHECK_INTERVAL` (15s), `COAUTHORING_SILENCE_TIMEOUT` (40s),
  `COAUTHORING_MARK_TTL` (3m), `COAUTHORING_LIVE_TEXT` (false).
- Số liệu: [COAUTHORING_METRICS.md](../operations/COAUTHORING_METRICS.md).

### Tắt gõ chung

1. Báo người soạn đóng các bài đang mở, rồi chờ câu dưới đây trả 0 dòng. Dòng còn lại là văn bản có chữ chưa nằm trong bài:
   mở bài đó một lần trong trình soạn để trang lưu, hoặc rút gọn nếu `html_problem` khác null.

   ```sql
   select revision_id, lesson_id, block_id, html_problem from learning_hub.draft_texts where html_number < last_number;
   ```

2. Đặt `COAUTHORING_LIVE_TEXT=false` ở **mọi** instance rồi khởi động lại. Trang đang mở chuyển sang lưu theo bài.
3. Không cần xóa bảng. Bài được lưu theo version trong lúc tắt sẽ bỏ văn bản cũ của nó, nên bật lại không đè lên phần đã
   lưu; bài không ai sửa dùng tiếp văn bản cũ.

Chữ đã lưu vào bài không mất ở bước nào. Bỏ qua bước 1 thì chữ gõ trong vài giây cuối có thể chưa vào bài: nó vẫn ở
`draft_texts` cho tới khi có người lưu bài đó.
