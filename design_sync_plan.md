## Đề xuất kiến trúc Đồng bộ Room ↔ Firestore & Quản lý Tài khoản (Clean Design)

Theo yêu cầu của bạn, chúng ta sẽ thiết kế tính năng này một cách chuẩn mực, **không port lại code Firestore cũ**, tận dụng triệt để nền tảng Room hiện có của `main` và kết hợp Firebase Auth / Firestore.

---

### 1. Nguyên tắc cốt lõi & Quyết định thiết kế
1. **Không dùng code cũ:** Xây dựng mới hoàn toàn các repository/sync worker gọn gàng, tương thích trực tiếp với Room entities (`User`, `Deck`, `Word`, `Setting`) hiện tại.
2. **Tách biệt dữ liệu theo `userId` (Firebase Auth UID):**
   - Khi chưa đăng nhập (Khách / Guest): Dùng `DEFAULT_USER_ID` ("user_default").
   - Khi đăng nhập Google thành công: Lấy `firebaseUser.uid` làm `userId` chính. Mỗi tài khoản Google sẽ có kho `Deck`, `Word`, `Setting` riêng biệt trong Room database.
3. **Chính sách xử lý Khách ↔ Tài khoản Google (Guest Merge vs Separate):**
   - **Đề xuất mượt mà nhất (Guest Auto-Migrate / Merge):** Khi người dùng đang học ở chế độ Khách (có dữ liệu với `DEFAULT_USER_ID`), sau đó bấm **Đăng nhập Google**, app sẽ tự động **chuyển (migrate) toàn bộ dữ liệu từ `DEFAULT_USER_ID` sang `firebaseUser.uid`** (hoặc gộp vào tài khoản Google đầu tiên) để người dùng không bị mất công sức đã học. Sau đó xóa sạch hoặc để trống `DEFAULT_USER_ID`.
4. **Cơ chế Đồng bộ 2 chiều Room ↔ Firestore (Two-way Sync):**
   - **Local-First:** Room luôn là nguồn sự thật (Source of Truth) cho UI. Mọi thao tác Thêm/Sửa/Xoá deck/word diễn ra tức thì trên Room.
   - **Background Sync / Realtime Sync:** 
     - Khi có mạng & đã đăng nhập: Lắng nghe hoặc đẩy các thay đổi lên Cloud Firestore (`users/{uid}/decks`, `users/{uid}/words`).
     - Sử dụng `updatedAt` (ISO-8601 UTC) và cờ `deleted` (soft delete) đã có sẵn trong schema của Room để giải quyết xung đột (Last-Write-Wins hoặc Merge).

---

### 2. Các bước triển khai chi tiết (Plan)

#### **Bước 1: Nâng cấp `AuthRepository` & Quản lý `userId` dòng chảy app**
- Thêm Flow/State cho `currentUserId`: trả về `firebaseUser?.uid ?: Constants.DEFAULT_USER_ID`.
- Viết hàm xử lý chuyển đổi dữ liệu khi đăng nhập (migrate guest data sang UID mới).

#### **Bước 2: Cập nhật DAO & Repository trong Room**
- Đảm bảo tất cả các query lấy Deck/Word/Setting đều lọc theo `userId` hiện tại thay vì hardcode.
- Thêm bảng hoặc trường đánh dấu trạng thái sync (`syncedToCloud: Boolean` hoặc timestamp `lastSyncedAt`) nếu cần, hoặc đồng bộ dựa trên `updatedAt`.

#### **Bước 3: Xây dựng `FirestoreSyncManager`**
- Kết nối Firebase Firestore (`com.google.firebase:firebase-firestore`).
- Các hàm chính:
  - `pushLocalChangesToCloud(userId)`: Đẩy các bản ghi thay đổi lên Firestore.
  - `pullCloudChangesToLocal(userId)`: Kéo dữ liệu từ Firestore về Room.
  - Tự động kích hoạt sync khi khởi động app hoặc khi trạng thái mạng/đăng nhập thay đổi.

#### **Bước 4: UI & Settings Integration**
- Hiển thị trạng thái đồng bộ (Đang đồng bộ, Đã đồng bộ, Lỗi kết nối) trong màn Cài đặt cạnh thông tin tài khoản.
- Nút "Đồng bộ ngay" (Sync Now) thủ công.

---

Bạn thấy hướng thiết kế và chính sách **tự động chuyển dữ liệu Khách sang tài khoản Google khi đăng nhập** (để không mất dữ liệu) có hợp lý không? Nếu bạn đồng ý, chúng ta sẽ bắt đầu hiện thực hoá từ **Bước 1 & 2**!
