# WordNest Admin Panel (`web-admin`)

Bảng điều khiển web (Vite + React + TypeScript + Firebase JS SDK v11) phục vụ **xem người dùng và dữ liệu học** của ứng dụng Android WordNest trên project Firebase `wordnest-10964`.

## 1. Tính năng hiện có (Giai đoạn 1 — Chỉ xem)
- **Đăng nhập quản trị (`/login`)**: Đăng nhập bằng Firebase Auth (email + mật khẩu), kiểm tra bắt buộc custom claim `admin === true` trước khi vào hệ thống. Tài khoản không có quyền admin sẽ bị đăng xuất ngay và hiện thông báo từ chối.
- **Tổng quan (`/`)**: Thống kê tổng số người dùng, số Tổ (chưa xóa), số từ (chưa xóa), biểu đồ tỉ lệ trạng thái học (`Trứng`, `Chim non`, `Chim bay`), và bảng danh sách người dùng kèm tìm kiếm (email/UID) & sắp xếp.
- **Người dùng (`/users`)**: Bảng người dùng đầy đủ, lọc theo trạng thái profile / có từ cần ôn hôm nay, sắp xếp và phân trang 20 dòng/trang.
- **Chi tiết người dùng (`/users/:uid`)**: Thống kê Số Tổ, Số từ, Cần ôn hôm nay; lọc theo từng Tổ, lọc theo trạng thái từ, tìm kiếm; hiển thị bảng từ (chỉ lấy bản ghi `deleted = false`).
- **Tương thích dữ liệu cũ**: Đọc đồng thời schema mới (`nameDeck`, `createAt`, chuỗi ISO-8601) lẫn schema cũ (`name`, `createdAt`, Firestore `Timestamp`), đọc được đường dẫn từ phẳng (`users/{uid}/words`) lẫn lồng cũ (`users/{uid}/decks/{deckId}/words`), tự bỏ qua document rác không có tên và hiển thị `[chưa có profile]` với người dùng chưa có document `users/{uid}`.
- **Kho Tổ chính thức (`/official-decks`) & Gemini AI (`/gemini-ai`)**: Bố cục khớp thiết kế `WordNest Admin Panel.html`, khóa thao tác ghi ở Giai đoạn 1 (`Chỉ xem · không ghi dữ liệu`).

## 2. Cấu hình Firebase Web SDK (chỉ dùng cấu hình công khai)
Tuyệt đối **không** đặt Service Account Key vào `web-admin/`.

1. Mở Firebase Console → project **`wordnest-10964`** → **Project settings** → **Your apps** → thêm Web App (nếu chưa có).
2. Sao chép file mẫu:
   ```bash
   cp web-admin/.env.example web-admin/.env.local
   ```
3. Điền `VITE_FIREBASE_API_KEY` và `VITE_FIREBASE_APP_ID` vào `web-admin/.env.local`.

## 3. Triển khai Firestore Security Rules & Indexes (BẮT BUỘC trước khi dùng thật)
Từ thư mục gốc repo:
```bash
firebase deploy --only firestore:rules,firestore:indexes
```
Quy tắc đã cấu hình trong `firestore.rules`:
- Người dùng thường chỉ đọc/ghi `users/{uid}` của chính mình.
- Admin (custom claim `admin: true`) chỉ có quyền **đọc** toàn bộ `users`, `collectionGroup('decks')`, `collectionGroup('words')`, `collectionGroup('history')`, `officialDecks`, `aiProxy`, `aiProxyLogs`.
- Mọi thao tác ghi từ Admin Panel đều bị chặn ở Giai đoạn 1.

## 4. Cấp quyền `admin: true` cho tài khoản quản trị
Từ thư mục `functions/` (sau khi thiết lập `GOOGLE_APPLICATION_CREDENTIALS` hoặc `gcloud auth application-default login`):
```bash
node scripts/set-admin-claim.js --grant admin@example.com
node scripts/set-admin-claim.js --check admin@example.com
```
Sau khi cấp claim, đăng xuất và đăng nhập lại trên Admin Panel để nhận ID token mới.

## 5. Chạy phát triển, kiểm thử và triển khai Hosting
```bash
# Chạy dev server (http://127.0.0.1:5173)
npm --prefix web-admin run dev

# Chạy unit test
npm --prefix web-admin test

# Build production
npm --prefix web-admin run build

# Triển khai lên Firebase Hosting
firebase deploy --only hosting
```
