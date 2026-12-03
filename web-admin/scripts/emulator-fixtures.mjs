#!/usr/bin/env node
/**
 * Khởi tạo tài khoản admin và user cục bộ trên Firebase Auth Emulator cho kiểm thử 004.
 * BẮT BUỘC đặt cả FIREBASE_AUTH_EMULATOR_HOST, FIRESTORE_EMULATOR_HOST và GCLOUD_PROJECT=demo-wordnest.
 * Tuyệt đối không dùng Service Account Key và không chạy trên project thật.
 */
import { initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';

const authHost = process.env.FIREBASE_AUTH_EMULATOR_HOST?.trim();
const firestoreHost = process.env.FIRESTORE_EMULATOR_HOST?.trim();
const projectId = (process.env.GCLOUD_PROJECT ?? process.env.FIREBASE_PROJECT_ID ?? '').trim();

if (!authHost || !firestoreHost) {
  console.error(
    '[emulator-fixtures] Từ chối chạy: bắt buộc đặt cả FIREBASE_AUTH_EMULATOR_HOST và FIRESTORE_EMULATOR_HOST.',
  );
  process.exit(1);
}

if (projectId !== 'demo-wordnest') {
  console.error(
    `[emulator-fixtures] Từ chối chạy: GCLOUD_PROJECT phải là "demo-wordnest" (hiện tại: "${projectId || '(trống)'}").`,
  );
  process.exit(1);
}

if (process.env.GOOGLE_APPLICATION_CREDENTIALS) {
  console.warn(
    '[emulator-fixtures] Cảnh báo: GOOGLE_APPLICATION_CREDENTIALS đang được đặt nhưng script này chỉ chạy với Emulator cục bộ.',
  );
}

const app = initializeApp({ projectId });
const auth = getAuth(app);

const FIXTURE_ACCOUNTS = [
  {
    uid: 'emulator-admin-1',
    email: 'admin@demo.wordnest.local',
    password: 'AdminDemo123!',
    displayName: 'Admin Emulator',
    claims: { admin: true },
  },
  {
    uid: 'emulator-user-1',
    email: 'user@demo.wordnest.local',
    password: 'UserDemo123!',
    displayName: 'User Emulator',
    claims: { admin: false },
  },
];

async function upsertAccount(account) {
  let userRecord;
  try {
    userRecord = await auth.getUserByEmail(account.email);
    userRecord = await auth.updateUser(userRecord.uid, {
      password: account.password,
      displayName: account.displayName,
    });
  } catch (err) {
    if (err && typeof err === 'object' && 'code' in err && err.code === 'auth/user-not-found') {
      userRecord = await auth.createUser({
        uid: account.uid,
        email: account.email,
        password: account.password,
        displayName: account.displayName,
      });
    } else {
      throw err;
    }
  }
  await auth.setCustomUserClaims(userRecord.uid, account.claims);
  return userRecord;
}

try {
  for (const account of FIXTURE_ACCOUNTS) {
    const rec = await upsertAccount(account);
    console.log(
      `[emulator-fixtures] Sẵn sàng: ${account.email} (uid=${rec.uid}, admin=${Boolean(account.claims.admin)})`,
    );
  }
  console.log('[emulator-fixtures] Hoàn tất nạp tài khoản kiểm thử trên project demo-wordnest.');
} catch (err) {
  console.error('[emulator-fixtures] Lỗi khi tạo tài khoản emulator:', err);
  process.exit(1);
}
