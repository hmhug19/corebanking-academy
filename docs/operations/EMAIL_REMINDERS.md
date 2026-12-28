# Email nhắc học

Backend gửi ba loại email cho người học: sắp đến hạn, quá hạn, và khi quản lý bấm "Nhắc học". Mặc định **tắt**. Thông báo
trong app không phụ thuộc email: email hỏng hay tắt thì thông báo vẫn như cũ.

## Trước khi bật

- [ ] Xác nhận quy định dữ liệu của ngân hàng: tên cán bộ, tên khóa, hạn và tiến độ đi qua máy chủ mail (v1 là Google).
- [ ] Nhập lịch nghỉ và ngày làm bù của năm hiện tại và năm sau. SQL gốc chỉ có ngày lễ 2026; thiếu thì email vẫn gửi vào
      ngày lễ và log có dòng `Working calendar has no day of <năm>` mỗi ngày.

      ```sql
      insert into learning_hub.working_calendar_days (calendar_date, day_type, note)
      values ('2027-01-01', 'HOLIDAY', 'Tết Dương lịch')
      on conflict (calendar_date) do nothing; -- ngày làm bù dùng day_type = 'MAKEUP_WORKDAY'
      ```

- [ ] Chạy [`2026-12-28-email-reminders.sql`](../sql/upgrade/2026-12-28-email-reminders.sql) **trước** khi bật tính năng.
- [ ] Cập nhật file Compose trên server: `/etc/core-academy-ci/compose.yaml` do root giữ, deploy image mới không tự thêm
      biến. Lấy từ `deploy/ci/compose.ci.yaml`.
- [ ] Kiểm tra server ra được cổng 587, chạy trên server:

      ```bash
      openssl s_client -starttls smtp -connect smtp.gmail.com:587 -brief </dev/null
      ```

## Tạo tài khoản gửi (Gmail)

1. Tạo một tài khoản Gmail riêng cho việc này, không dùng tài khoản cá nhân.
2. Bật xác minh 2 bước, rồi tạo **mật khẩu ứng dụng** ở <https://myaccount.google.com/apppasswords>.
3. Đặt mật khẩu ứng dụng vào `MAIL_PASSWORD` trong `.env.ubuntu` trên server (quyền 600). Không đặt vào `.env` ở gốc repo
   vì file đó đang được git theo dõi, và không gửi qua chat.

Gmail giới hạn số thư mỗi ngày theo tài khoản; giữ `EMAIL_DAILY_LIMIT` thấp hơn hạn mức đó.

## Cấu hình

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `EMAIL_REMINDER_ENABLED` | `false` | Bật tính năng |
| `EMAIL_REDIRECT_TO` | trống | Chế độ thử: có giá trị thì mọi thư về đây |
| `EMAIL_ALLOWED_ADDRESSES` | trống | Địa chỉ cụ thể được nhận, cách nhau bằng dấu phẩy |
| `EMAIL_ALLOWED_DOMAINS` | trống | Tên miền được nhận, khớp chính xác, không gồm tên miền con |
| `EMAIL_DAILY_LIMIT` | `400` | Số thư tối đa trong 24 giờ, chung cho mọi instance |
| `EMAIL_REMINDER_POLL` | `60s` | Khoảng cách giữa hai lượt chạy |
| `APP_WEB_BASE_URL` | theo `SCORM_LMS_ORIGIN` | Gốc của link trong thư |
| `MAIL_HOST`, `MAIL_PORT` | trống, `587` | Máy chủ SMTP |
| `MAIL_SECURITY` | `starttls` | `starttls` (bắt buộc mã hóa), `ssl`, hoặc `none` cho SMTP giả trên máy dev |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | trống | Để trống cả hai với relay nội bộ không cần đăng nhập |
| `MAIL_FROM`, `MAIL_FROM_NAME` | trống, `CHAN Academy` | Người gửi |

Cả hai danh sách được phép đều trống thì không gửi cho ai. Đổi biến phải **recreate** container; `restart` không nạp biến mới.

Bật mà thiếu cấu hình thì backend vẫn chạy, email coi như tắt, và log có `Reminder emails stay off: missing or invalid`
kèm tên biến.

## Bật lần đầu

1. Chạy script SQL, deploy backend với `EMAIL_REMINDER_ENABLED=false`, rồi deploy frontend.
2. **Chạy thử với hộp thư test, trên môi trường thử.** Chế độ này vẫn ghi là đã nhắc: chạy trên production thì người học
   sẽ không nhận lại các thư đó.

   ```dotenv
   EMAIL_REMINDER_ENABLED=true
   EMAIL_REDIRECT_TO=hop-thu-test@example.com
   MAIL_HOST=smtp.gmail.com
   MAIL_USERNAME=tai-khoan-gui@gmail.com
   MAIL_PASSWORD=...
   MAIL_FROM=tai-khoan-gui@gmail.com
   ```

   Log khởi động phải có `Reminder emails are on, in trial mode`. Tiêu đề mọi thư bắt đầu bằng `[THỬ]`.
3. Bỏ `EMAIL_REDIRECT_TO`, đặt `EMAIL_ALLOWED_ADDRESSES` là vài người đồng ý thử.
4. Mở rộng bằng `EMAIL_ALLOWED_DOMAINS`.

Nhắc hạn và khóa quá hạn có trước lúc bật không được gửi, nên lần bật đầu không gửi dồn. Tắt rồi bật lại cũng vậy.

## Thư được gửi khi nào

- Chỉ ngày làm việc theo `working_calendar_days`. Thư tự động 8:30–11:30, thư quản lý nhắc 8:00–17:00.
- Thư quản lý nhắc chờ 5 phút sau lần bấm đầu để gộp các khóa của cùng một người.
- Mỗi người tối đa một thư tự động mỗi ngày. Mỗi nghĩa vụ học báo quá hạn một lần.
- Lỗi tạm thời thử lại sau 5, 15 rồi 45 phút. Máy chủ mail không dùng được thì cả lượt dừng và thử lại sau 5 phút.

## Theo dõi

```sql
-- Số thư 7 ngày qua theo trạng thái và lý do
select kind, status, reason_code, redirected, count(*)
from learning_hub.email_deliveries
where planned_at > now() - interval '7 days'
group by 1, 2, 3, 4 order by 1, 2, 3;

-- Đang bật từ lúc nào, có tạm dừng không
select enabled_at, paused from learning_hub.email_reminder_state;
```

| Trạng thái | Nghĩa |
|---|---|
| `pending`, `sending` | Đang chờ, đang gửi |
| `sent` | Máy chủ mail đã nhận; không có nghĩa là người học đã đọc |
| `skipped` | Không gửi vì lý do ở `reason_code`, ví dụ `COMPLETED`, `NO_EMAIL`, `ADDRESS_NOT_ALLOWED`, `OPTED_OUT` |
| `failed` | Máy chủ từ chối (`SMTP_REJECTED`) hoặc hết lượt thử (`SMTP_TEMPORARY`) |
| `uncertain` | Mất liên lạc khi đang gửi; không gửi lại để tránh thư trùng |
| `expired` | Hết giờ mà chưa gửi được; thư tự động được lập lại vào ngày làm việc kế tiếp |

`pending` với `SMTP_UNAVAILABLE` kéo dài: sai mật khẩu, hết hạn mức Gmail, hoặc server không ra được cổng SMTP.

Log có mã thư, loại, trạng thái, mã lý do và mã SMTP; không có địa chỉ hay nội dung. Meter
`learning.reminder.email` đếm thư theo `kind`, `status`, `reason`; cách đọc meter xem [ASSISTANT_METRICS.md](ASSISTANT_METRICS.md).

## Dừng khẩn cấp

Dừng ngay trước thư kế tiếp, không cần khởi động lại:

```sql
update learning_hub.email_reminder_state set paused = true;
```

Chạy tiếp: đặt `paused = false`. Thư đã quá hạn gửi trong lúc dừng sẽ bị bỏ, không gửi dồn.

Tắt hẳn: đặt `EMAIL_REMINDER_ENABLED=false` rồi recreate container. Ứng dụng ẩn mọi phần liên quan tới email.

## Rollback

1. Tắt hẳn như trên.
2. Deploy lại image trước. Bản cũ chạy được với các bảng mới.
3. Chỉ khi muốn xóa dữ liệu email: chạy
   [`2026-12-28-email-reminders.rollback.sql`](../sql/upgrade/2026-12-28-email-reminders.rollback.sql). Lịch sử thư và lựa
   chọn tắt email của người học sẽ mất.

## Đổi sang mail nội bộ

Chỉ đổi cấu hình: `MAIL_HOST`, `MAIL_PORT`, `MAIL_SECURITY`, `MAIL_FROM`, và `MAIL_USERNAME`/`MAIL_PASSWORD` nếu relay cần
đăng nhập. Chạy lại bước thử với `EMAIL_REDIRECT_TO` trên môi trường thử trước. Máy chủ dùng chứng chỉ nội bộ thì JVM trong
container phải tin CA đó.
