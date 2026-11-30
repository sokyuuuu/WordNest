## Kế hoạch triển khai Đồng bộ Firestore & Quản lý Tài khoản (Clean Sync Engine)

Để thực hiện đồng bộ 2 chiều Room ↔ Firestore và tự động chuyển đổi dữ liệu Khách (Guest) sang Tài khoản Google (`userId`), chúng ta sẽ tiến hành theo các bước cấu phần sau:

### 1. Cơ chế Lưu trữ & Tài khoản trong Room
- **Đảm bảo User tồn tại:** Khi đăng nhập Google (có `FirebaseUser`), tạo hoặc cập nhật bản ghi `User` trong bảng Room ứng với `uid` của họ (lưu `email`, `displayName`, `lastLoginAt`).
- **Migration dữ liệu Khách (Guest Migration):**
  - Khi app khởi động hoặc khi chuyển từ trạng thái `user_default` sang một `googleUid` mới:
    - Kiểm tra xem `googleUid` đã có dữ liệu `Deck` nào chưa.
    - Nếu `googleUid` chưa có gì, nhưng `user_default` có dữ liệu (`decks` hoặc `words`), thực hiện câu lệnh SQL update `user_id` từ `user_default` sang `googleUid` cho toàn bộ `Deck` và tạo `User` tương ứng.
    - Sau đó xóa sạch dữ liệu cũ của `user_default` để tránh trùng lặp.

### 2. Mô hình Firestore Sync (Không dùng code cũ)
- **Cấu trúc Firestore Collection:**
  - `users/{uid}` (Lưu thông tin profile user)
  - `users/{uid}/decks/{deckId}` (Lưu các bộ từ vựng, sync theo `updatedAt`, `deleted`)
  - `users/{uid}/words/{wordId}` (Lưu các từ vựng thuộc deck, sync theo `updatedAt`, `deleted`)
- **Quá trình Sync (Last-Write-Wins dựa trên `updatedAt`):**
  - **Push:** Khi user thêm/sửa/xoá deck hoặc word trên Room, đẩy lên Firestore.
  - **Pull:** Khi mở app hoặc có kết nối mạng, lắng nghe/tải từ Firestore về, so sánh `updatedAt` (UTC ISO string) với bản ghi local trong Room:
    - Nếu Cloud mới hơn Local → Cập nhật Local Room.
    - Nếu Local mới hơn Cloud → Đẩy lên Cloud.
    - Nếu trùng `updatedAt` → Giữ nguyên.

### 3. Tích hợp Gradle Dependency cho Firestore
- Bổ sung `firebase-firestore` vào `app/build.gradle.kts` (sử dụng chung Firebase BoM `34.19.0` hiện có).

---
Bây giờ tôi sẽ tiến hành thêm `firebase-firestore` vào gradle và dựng bộ quản lý sync. Bạn có muốn tôi thực hiện luôn không?
