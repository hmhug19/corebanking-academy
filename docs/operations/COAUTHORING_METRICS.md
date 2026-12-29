# Số liệu vận hành của đồng biên soạn

Tên meter bắt đầu bằng `coauthoring.`. Tag chỉ nhận giá trị trong một tập nhỏ cố định; **không có mã người dùng, mã khóa,
mã khối hay chữ của bài** trong tên meter, tag hoặc log. Cách mở `/actuator/metrics` ở management port riêng: xem
[ASSISTANT_METRICS.md](ASSISTANT_METRICS.md#bật-và-đọc). Endpoint đòi JWT như API thường.

```bash
curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8020/actuator/metrics/coauthoring.text.oldest_unsaved
curl -s -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:8020/actuator/metrics/coauthoring.text.refused?tag=reason:size"
```

| Meter | Loại | Tag | Cho biết |
| ----- | ---- | --- | -------- |
| `coauthoring.pages` | Gauge | | Số trang đang nối vào **instance này**, cập nhật mỗi 15 giây. Cộng các instance lại |
| `coauthoring.people` | Gauge | | Số người đang nối vào instance này; một người ở hai instance được đếm ở cả hai |
| `coauthoring.drafts` | Gauge | | Số bản nháp có người nối vào instance này |
| `coauthoring.text.changes` | Counter | | Thay đổi của văn bản gõ chung đã ghi; tính theo phút ở nơi thu thập |
| `coauthoring.text.oldest_unsaved` | Gauge (giây) | | Văn bản chờ lưu HTML lâu nhất, tính từ lần gõ cuối. Của **cả DB**, mọi instance báo cùng số |
| `coauthoring.text.refused` | Counter | `reason` (`off`, `gone`, `stopped`, `schema`, `size`, `long`, `images`) | Lần lưu văn bản bị từ chối |
| `coauthoring.publish.text_behind` | Counter | | Lần xuất bản bị dừng vì còn văn bản chưa lưu xong |

## Đọc số

- `oldest_unsaved` bình thường dưới 15 giây khi có người gõ. Lớn hơn nhiều mà `pages` bằng 0: người gõ cuối đã đóng
  trang trước khi HTML kịp lưu. Không mất chữ; HTML được lưu khi có người mở lại bài hoặc khi xuất bản. Văn bản quá dài
  không tính vào số này vì đang chờ người soạn rút gọn.
- `refused{reason=stopped}` tăng một ít quanh mỗi lần xuất bản là bình thường: trang tự gửi lại.
- `refused{reason=schema}` tăng sau khi triển khai frontend mới: còn trang cũ chưa tải lại.
- `refused{reason=off}` tăng khi vừa tắt cờ: các trang đang mở chuyển sang lưu theo bài.
