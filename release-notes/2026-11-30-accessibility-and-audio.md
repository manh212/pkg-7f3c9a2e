# Nhật ký cập nhật Meridian

## 30/11/2026 · Âm lượng, âm thanh và điều khiển đọc

### Thay đổi

* Khi **Tự động** chọn cấu hình **Rất nhanh** (AAudio MMAP), Meridian tạm dùng AudioTrack trong lúc có âm thanh từ ứng dụng khác, chẳng hạn khi phát video. Khi âm thanh ngoài đã dừng ổn định, Meridian đợi câu đang đọc kết thúc rồi quay lại cấu hình trước đó.
* Báo cáo đo độ trễ 10 giây hiển thị thời gian từ thao tác đến phản hồi âm thanh, gồm mức trung bình, thấp nhất, cao nhất và tối đa 10 thao tác gần nhất. Báo cáo đánh dấu các thao tác bị ngắt hoặc chưa có âm thanh.
* Khi duyệt nội dung web, Meridian giữ điều khiển đọc đang dùng. Đã bỏ công tắc đổi điều khiển đọc khi bắt đầu chọn văn bản và ẩn các thao tác chỉnh sửa không phù hợp trên nội dung web chỉ đọc.

### Sửa lỗi

* Khi Meridian đang đọc, thay đổi âm lượng vẫn có hiệu lực. Lời báo phần trăm được bỏ qua để câu đang đọc tiếp tục, kể cả khi đã bật tùy chọn đọc thay đổi âm lượng.
* Chỉnh âm lượng phương tiện giữ nguyên mức âm lượng trợ năng, kể cả khi Meridian đang đọc hoặc lời báo phần trăm trước đó còn phát. Nếu giọng nói được định tuyến qua luồng **Phương tiện**, giọng nói và video cùng dùng mức âm lượng của luồng đó.
* Sửa trường hợp AudioTrack có thể bị giữ lại sau khi âm thanh ngoài kết thúc. Meridian tiếp tục theo dõi nếu video phát lại trong lúc chờ hoặc nếu rút tai nghe khi video còn phát.
* Đồng bộ trạng thái cử chỉ nhiều ngón, chạm đúp và theo dõi chạm khi bật hoặc tắt khám phá bằng chạm. Sửa trường hợp phím âm lượng còn được ghi nhận là đang giữ sau khi bị ngắt.

[Kiểm thử điều khiển đọc và âm thanh](https://github.com/manh212/pkg-7f3c9a2e/actions/runs/46325214760) · [Kiểm thử bản sửa âm lượng và chuyển chế độ](https://github.com/manh212/pkg-7f3c9a2e/actions/runs/46328374405/job/141552490198)

## 29/11/2026 · Tiếp cận Google Play

### Tính năng mới

* Trong màn hình duyệt và tìm kiếm, mỗi ứng dụng có một tiêu điểm. Meridian đọc tên và thông tin liên quan như điểm sao, dung lượng hoặc trạng thái đã cài đặt. Khi dòng đó có thao tác **Cài đặt**, vuốt lên hoặc xuống tại tiêu điểm để chọn thao tác.
* Trong trang chi tiết, **Cài đặt** là nút chính. Vuốt lên hoặc xuống tại nút để chọn thao tác khác, chẳng hạn **Chọn một thiết bị**. Xếp hạng, độ tuổi, dung lượng và lượt tải được đọc gọn cùng nhau. Các thao tác xem đánh giá, xem phân loại độ tuổi, phát đoạn giới thiệu và mở ảnh chụp màn hình vẫn có thể sử dụng.
* Trong **Cập nhật ứng dụng**, mỗi ứng dụng có các thao tác riêng theo trạng thái, gồm **Cập nhật**, **Thử lại** hoặc mở rộng thông tin. **Cập nhật tất cả** là nút riêng.

### Thay đổi

* Gộp tên người đánh giá, số sao, ngày và nội dung đánh giá thành một lượt đọc. Có thể đánh dấu hữu ích hoặc không hữu ích, mở tùy chọn và đọc phản hồi của nhà phát triển khi các thao tác đó xuất hiện.

### Sửa lỗi

* Bỏ lượt dừng trùng trên nhãn và nút con đã được đưa vào thao tác của ứng dụng. Các điều khiển chưa nhận diện vẫn đi theo thứ tự điều hướng của Google Play.

[Kiểm thử Google Play](https://github.com/manh212/pkg-7f3c9a2e/actions/runs/46284711296)

Các lượt kiểm thử tự động trên đã hoàn tất thành công. Thứ tự tiêu điểm trong Google Play và việc chuyển chế độ âm thanh trên điện thoại thực tế chưa được xác minh.
