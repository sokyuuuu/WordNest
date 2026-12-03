#!/usr/bin/env node
/**
 * Script cấp / thu hồi custom claim `admin: true` cho tài khoản Firebase Auth (project wordnest-10964).
 *
 * Bảo mật:
 * - Chỉ chạy ở máy quản trị hoặc CI, KHÔNG đưa vào web-admin hay commit service account key vào git.
 * - Dùng Application Default Credentials (`gcloud auth application-default login`)
 *   hoặc biến môi trường `GOOGLE_APPLICATION_CREDENTIALS=/duong/dan/serviceAccount.json`.
 * - Hỗ trợ chạy với Auth Emulator nếu đặt `FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099`.
 *
 * Cách dùng (chạy từ thư mục `functions/`):
 *   node scripts/set-admin-claim.js --grant admin@example.com
 *   node scripts/set-admin-claim.js --revoke admin@example.com
 *   node scripts/set-admin-claim.js --check admin@example.com
 */

const { initializeApp, applicationDefault } = require("firebase-admin/app");
const { getAuth } = require("firebase-admin/auth");

async function main() {
  const [, , action, identifier] = process.argv;
  if (!["--grant", "--revoke", "--check"].includes(action) || !identifier) {
    console.error("Cách dùng:");
    console.error("  node scripts/set-admin-claim.js --grant <email-hoac-uid>");
    console.error("  node scripts/set-admin-claim.js --revoke <email-hoac-uid>");
    console.error("  node scripts/set-admin-claim.js --check <email-hoac-uid>");
    process.exit(1);
  }

  const projectId = process.env.GCLOUD_PROJECT || process.env.FIREBASE_PROJECT_ID || "wordnest-10964";
  const isEmulator = Boolean(process.env.FIREBASE_AUTH_EMULATOR_HOST);

  initializeApp(
    isEmulator
      ? { projectId }
      : { credential: applicationDefault(), projectId },
  );

  const auth = getAuth();
  const user = identifier.includes("@")
    ? await auth.getUserByEmail(identifier)
    : await auth.getUser(identifier);

  const existingClaims = user.customClaims || {};

  if (action === "--check") {
    console.log({
      uid: user.uid,
      email: user.email,
      customClaims: existingClaims,
      isAdmin: existingClaims.admin === true,
    });
    return;
  }

  if (action === "--grant") {
    await auth.setCustomUserClaims(user.uid, { ...existingClaims, admin: true });
    console.log(`Đã cấp claim admin: true cho ${user.email || user.uid} (uid=${user.uid}).`);
    console.log("Lưu ý: người dùng cần đăng xuất và đăng nhập lại trên Admin Panel để nhận token mới.");
    return;
  }

  if (action === "--revoke") {
    const nextClaims = { ...existingClaims };
    delete nextClaims.admin;
    await auth.setCustomUserClaims(user.uid, nextClaims);
    console.log(`Đã thu hồi claim admin của ${user.email || user.uid} (uid=${user.uid}).`);
  }
}

main().catch((err) => {
  console.error("Thao tác thất bại:", err.message || err);
  process.exit(1);
});
