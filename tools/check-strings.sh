#!/usr/bin/env bash
# tools/check-strings.sh — Kiểm tra thuật ngữ sai & chuẩn bỏ dấu trong mã nguồn và tài liệu thiết kế.
# Chạy từ thư mục gốc repo:
#   bash tools/check-strings.sh            # chế độ chuẩn (áp dụng whitelist chú thích/bảng định nghĩa)
#   bash tools/check-strings.sh --baseline # chế độ thô (không áp dụng whitelist, dùng để đo baseline)
set -u

BASELINE_MODE=0
if [ "${1:-}" = "--baseline" ]; then
  BASELINE_MODE=1
fi

SCOPE=("app/src/main" "web-admin/src" "design")
EXCL=(--exclude-dir=build --exclude-dir=node_modules --exclude-dir=dist --exclude="*.png" --exclude="*.jpg" --exclude="*.webp" --exclude="*.ico")

fail=0

filter_common() {
  grep -v "\.test\.ts" | grep -v "/test/"
}

# Loại trừ cụm từ tiếng Việt hợp lệ chứa chuỗi con "bộ từ" (đồng bộ từ vựng, toàn bộ từ bên trong).
filter_term_false_positives() {
  grep -viE "đồng bộ từ|toàn bộ từ"
}

# Whitelist các dòng KHÔNG phải chuỗi hiển thị người dùng hoặc là bảng định nghĩa quy chuẩn (T007):
# - design/ui_strings_standard.md: chứa cột "Không dùng" để quy định chuẩn.
# - design/style_guide.md:140: bảng ánh xạ khái niệm "| Bộ từ | Tổ |".
# - Chú thích code (//, /*, *) không hiển thị cho người dùng (FR-010).
filter_whitelist() {
  if [ "$BASELINE_MODE" -eq 1 ]; then
    cat
    return
  fi
  grep -v "^design/ui_strings_standard\.md:" \
    | grep -v "^design/style_guide\.md:140:" \
    | grep -vE "^[^:]+:[0-9]+:[[:space:]]*(//|/\*|\*)" \
    | grep -vE "DeckDetailViewModelTest|fixture"
}

echo "== Nhóm 1: Thuật ngữ sai (Tủ, bộ thẻ, bộ từ) =="
term_hits="$(
  grep -rniE "\"[^\"]*(^|[[:space:]“])Tủ([[:space:]”.,!?:;][^\"]*)?\"|'[^']*(^|[[:space:]“])Tủ([[:space:]”.,!?:;][^']*)?'|bộ thẻ|bộ từ" "${SCOPE[@]}" "${EXCL[@]}" 2>/dev/null \
    | filter_common \
    | filter_term_false_positives \
    | filter_whitelist
)"
if [ -n "$term_hits" ]; then
  printf "%s\n" "$term_hits"
  term_count="$(printf "%s\n" "$term_hits" | wc -l | tr -d ' ')"
  echo "--> Phát hiện $term_count dòng vi phạm nhóm 1."
  fail=1
else
  echo "OK: 0 dòng"
fi

echo ""
echo "== Nhóm 2: Chuẩn dấu không chuẩn (xoá, huỷ, khoá, tuỳ, tỉ lệ, hoá, hoà) =="
tone_hits="$(
  grep -rnE "xoá|Xoá|huỷ|Huỷ|khoá|Khoá|tuỳ|Tuỳ|tỉ lệ|Tỉ lệ|(^|[[:space:]\"'(“])(hoá|Hoá|hoà|Hoà)([[:space:]\"')”.,!?:;]|$)" "${SCOPE[@]}" "${EXCL[@]}" 2>/dev/null \
    | filter_common \
    | filter_whitelist
)"
if [ -n "$tone_hits" ]; then
  printf "%s\n" "$tone_hits"
  tone_count="$(printf "%s\n" "$tone_hits" | wc -l | tr -d ' ')"
  echo "--> Phát hiện $tone_count dòng vi phạm nhóm 2."
  fail=1
else
  echo "OK: 0 dòng"
fi

exit "$fail"
