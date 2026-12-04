# Quy chuẩn chuỗi hiển thị – WordNest

> **Nguồn sự thật duy nhất** cho toàn bộ văn bản hiển thị cho người dùng trên Android (`app/src/main`) và Web Admin (`web-admin/src`), áp dụng từ gói `003` và cho mọi chuỗi mới phát sinh ở các gói `004`–`007`.
> Tham chiếu từ [Style guide](./style_guide.md) (mục 8 & mục 11) và [ROADMAP v1.2](../specs/ROADMAP-v1.2.md).

---

## 1. Bảng thuật ngữ chuẩn

| Khái niệm | Gọi là (chuẩn) | Không dùng | Ghi chú |
|---|---|---|---|
| Bộ từ vựng | **Tổ** (đầy đủ: **Tổ từ vựng**) | Tủ, bộ thẻ, bộ từ, thẻ từ | Dùng **Tổ** ở nút, tiêu đề ngắn, nhãn cột; dùng **Tổ từ vựng** khi cần giải thích rõ ngữ cảnh (lần đầu, hộp thoại gộp dữ liệu, hộp thoại xác nhận). Không thay máy móc các từ khác nghĩa như "tổ chức", "tổng". |
| Từ mới thêm | **Trứng** | trứng non, thẻ mới | Giữ nguyên motif chim theo style guide. |
| Từ đang học | **Chim non** | chim nhỏ, đang học | Giữ nguyên motif chim theo style guide. |
| Từ đã thuộc | **Chim bay** | đã thuộc (làm tên trạng thái), hoàn thành | Dùng "Chim bay" cho nhãn trạng thái từ; "Đã thuộc" chỉ dùng cho hành động/thống kê phiên học. |
| Đếm ngày học liên tiếp | **Ngày ấp trứng** | streak, chuỗi ngày | Dạng ngắn trên pill: `N/M ngày ấp`. |
| Màn hình thống kê | **Đàn chim của bạn** | thống kê dữ liệu | Giữ tiêu đề tab là **Thống kê**, tiêu đề nội dung giữ motif **Đàn chim của bạn**. |
| Từ cần ôn hôm nay | **(N) từ cần ôn** / **đến hạn** | từ quá hạn | Thống nhất giữa Android và Web Admin. |
| Lượt học | **Phiên học** | buổi học | Ưu tiên **phiên học** cho chuỗi mới (006–007); giữ ổn định tiêu đề hiện có nếu không gây nhầm lẫn. |

### Nhãn thanh điều hướng dưới (Android)
- Giữ cố định 4 mục: **Trang chủ · Các Tổ · Thống kê · Cài đặt** (route `decks` không đổi).

---

## 2. Bảng chuẩn bỏ dấu tiếng Việt (kiểu mới)

Áp dụng thống nhất **kiểu bỏ dấu mới** (đặt dấu thanh ở nguyên âm thứ hai trong vần `oa, uy`) và chốt dùng **tỷ lệ** để đồng bộ với [ROADMAP v1.2](../specs/ROADMAP-v1.2.md) cùng các gói `004`–`007`.

| Chuẩn (bắt buộc dùng) | Không dùng |
|---|---|
| xóa / Xóa | xoá / Xoá |
| hủy / Hủy | huỷ / Huỷ |
| khóa / Khóa | khoá / Khoá |
| từ khóa | từ khoá |
| tùy (chọn) / Tùy | tuỳ / Tuỳ |
| tỷ lệ / Tỷ lệ | tỉ lệ / Tỉ lệ |
| hóa / Hóa (vô hiệu hóa, chuẩn hóa, mã hóa) | hoá / Hoá |
| hòa / Hòa | hoà / Hoà |

**Ngoại lệ & phạm vi áp dụng:**
- Áp dụng cho **chuỗi hiển thị cho người dùng** trên Android, Web Admin và tài liệu tiếng Việt của dự án.
- **Không** biến đổi nội dung do người dùng tự nhập (tên Tổ, nghĩa, câu ví dụ, ghi chú).
- **Không** đổi tên bảng, tên cột Room, route điều hướng hay key Firestore hiện có.
- Giữ nguyên danh từ chuyên ngành/tên riêng (ví dụ: Tổ, hóa học, tên riêng).

---

## 3. Quy tắc viết câu & mẫu chuẩn (mở rộng mục 8 Style guide)

1. **Giọng điệu**: ngắn gọn, thân thiện, nói như một người bạn; dùng đúng dấu câu tiếng Việt, không dùng dấu ba chấm `...` thay cho nội dung cần nói.
2. **Nhãn nút hành động**: bắt đầu bằng động từ — `"Hủy"`, `"Xóa"`, `"Lưu"`, `"Tạo Tổ"`, `"Thêm từ"`, `"Thêm vào Tổ của tôi"`.
3. **Thông báo lỗi & xác thực**: viết **trọn câu**, luôn nêu rõ **(a) chuyện gì xảy ra** + **(b) người dùng nên làm gì** (ví dụ: `"Chưa nhập nghĩa tiếng Việt. Hãy nhập nghĩa của từ rồi lưu lại."`).
4. **Hộp thoại xác nhận xóa** (FR-004, FR-005 — quyết định chốt: nêu rõ đối tượng bị xóa, hệ quả với dữ liệu liên quan, ghi rõ `"Hành động này không thể hoàn tác."` cho thao tác xóa Tổ kèm toàn bộ từ bên trong, nút `"Hủy"` / `"Xóa"`):
   - **Xóa Tổ**:
     - Tiêu đề: `Xóa Tổ từ vựng?`
     - Nội dung: `Xóa Tổ “<tên Tổ>”? Toàn bộ từ bên trong cũng sẽ bị xóa. Hành động này không thể hoàn tác.`
     - Nút: `Hủy` / `Xóa`
   - **Xóa từ**:
     - Tiêu đề: `Xóa từ vựng?`
     - Nội dung: `Xóa từ “<từ>” khỏi Tổ này? Từ sẽ mất khỏi Tổ, kết quả tìm kiếm và thống kê.`
     - Nút: `Hủy` / `Xóa`
5. **Thông báo lỗi phát âm (TTS)**:
   - `Chưa cài dữ liệu phát âm tiếng Anh. Bật giọng đọc trong Cài đặt máy để nghe được.`
6. **Thông báo trùng tên / trùng từ**:
   - Trùng tên Tổ: `Tên Tổ “<tên>” đã tồn tại. Hãy chọn tên khác rồi lưu lại.`
   - Trùng từ trong Tổ: `Từ “<từ>” đã có trong Tổ này. Hãy nhập từ khác hoặc sửa từ hiện có.`
7. **Thông báo lỗi Firestore trên Web Admin (`mapFirestoreErrorMessage`)**:
   - Mỗi mã lỗi nêu rõ nguyên nhân và bước xử lý; giữ tên tệp/trường/lệnh kỹ thuật bằng dạng `code` (ví dụ `admin: true`, `firestore.rules`, `firestore.indexes.json`).

---

## 4. Quy chuẩn biểu tượng Tổ (FR-012)

Danh sách 10 mã biểu tượng chuẩn (lưu trong Room & Firestore, đồng bộ với `DeckStyle.AVAILABLE_ICONS` trên Android):

| Mã lưu trữ | Emoji | Nhãn hiển thị tiếng Việt | Giá trị cũ tương thích đọc (fallback) |
|---|---|---|---|
| `book` | 📚 | Sách | `sách`, `sach` |
| `plane` | ✈️ | Du lịch | `máy bay`, `may bay`, `du lịch`, `du lich`, `flight` |
| `globe` | 🌍 | Thế giới | `địa cầu`, `dia cau`, `quả cầu`, `qua cau`, `thế giới`, `the gioi`, `language` |
| `bulb` | 💡 | Ý tưởng | `bóng đèn`, `bong den`, `ý tưởng`, `y tuong` |
| `briefcase` | 💼 | Công việc | `cặp`, `cap`, `công việc`, `cong viec`, `work` |
| `school` | 🎓 | Học tập | `trường học`, `truong hoc`, `học tập`, `hoc tap` |
| `code` | 💻 | Lập trình | `mã nguồn`, `ma nguon`, `lập trình`, `lap trinh`, `công nghệ`, `cong nghe` |
| `music` | 🎵 | Âm nhạc | `âm nhạc`, `am nhac`, `nhạc`, `nhac` |
| `favorite` | ❤️ | Yêu thích | `yêu thích`, `yeu thich`, `trái tim`, `trai tim` |
| `star` | ⭐ | Nổi bật | `ngôi sao`, `ngoi sao`, `sao`, `nổi bật`, `noi bat` |

- Khi gặp giá trị không nằm trong bảng trên (hoặc rỗng): hiển thị fallback an toàn `🪺` + nhãn mặc định (hoặc chuỗi gốc đã trim), **không crash, không vỡ giao diện**.

---

## 5. Danh mục kiểm kê & kiểm tra tự động

- Danh mục đầy đủ các chuỗi đã rà soát và sửa trong gói `003`: xem [specs/003-spelling-terminology/inventory.md](../specs/003-spelling-terminology/inventory.md).
- Kiểm tra tự động từ thư mục gốc repo:
  ```bash
  bash tools/check-strings.sh
  ```
