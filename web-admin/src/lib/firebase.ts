import { initializeApp, getApps, type FirebaseApp } from 'firebase/app';
import { connectAuthEmulator, getAuth, type Auth } from 'firebase/auth';
import { connectFirestoreEmulator, getFirestore, type Firestore } from 'firebase/firestore';

export interface FirebasePublicConfig {
  apiKey: string;
  authDomain: string;
  projectId: string;
  storageBucket: string;
  messagingSenderId: string;
  appId: string;
}

export interface FirebaseServices {
  app: FirebaseApp;
  auth: Auth;
  db: Firestore;
}

const env = import.meta.env;

export const firebaseConfig: FirebasePublicConfig = {
  apiKey: (env.VITE_FIREBASE_API_KEY ?? '').trim(),
  authDomain: (env.VITE_FIREBASE_AUTH_DOMAIN ?? 'wordnest-10964.firebaseapp.com').trim(),
  projectId: (env.VITE_FIREBASE_PROJECT_ID ?? 'wordnest-10964').trim(),
  storageBucket: (env.VITE_FIREBASE_STORAGE_BUCKET ?? 'wordnest-10964.firebasestorage.app').trim(),
  messagingSenderId: (env.VITE_FIREBASE_MESSAGING_SENDER_ID ?? '807419825300').trim(),
  appId: (env.VITE_FIREBASE_APP_ID ?? '').trim(),
};

export const useEmulators = String(env.VITE_USE_EMULATORS ?? '').toLowerCase() === 'true';

/**
 * Firebase Web SDK cần tối thiểu `apiKey`, `projectId` và `appId` (hoặc chế độ Emulator cục bộ).
 * Tuyệt đối không dùng Service Account Key phía web.
 */
export const isFirebaseConfigured = Boolean(
  firebaseConfig.projectId && (useEmulators || (firebaseConfig.apiKey && firebaseConfig.appId)),
);

/** Chỉ cho phép chế độ xem thử ở môi trường DEV; bản build production luôn bắt buộc Firebase Auth thật. */
export const isDevDemoAllowed = import.meta.env.DEV;

let cachedServices: FirebaseServices | null = null;
let emulatorsConnected = false;

/**
 * Trả về tham chiếu singleton ổn định cho `{ app, auth, db }` để tránh vòng lặp `useEffect`.
 * Trả `null` nếu thiếu cấu hình công khai và không bật Emulator.
 */
export function getFirebaseServices(): FirebaseServices | null {
  if (!isFirebaseConfigured) return null;
  if (cachedServices) return cachedServices;

  const configToUse: FirebasePublicConfig = useEmulators
    ? {
        ...firebaseConfig,
        apiKey: firebaseConfig.apiKey || 'demo-emulator-api-key',
        appId: firebaseConfig.appId || '1:807419825300:web:emulator',
      }
    : firebaseConfig;

  const app = getApps().length > 0 ? getApps()[0] : initializeApp(configToUse);
  const auth = getAuth(app);
  const db = getFirestore(app);

  if (useEmulators && !emulatorsConnected) {
    connectAuthEmulator(auth, 'http://127.0.0.1:9099', { disableWarnings: true });
    connectFirestoreEmulator(db, '127.0.0.1', 8080);
    emulatorsConnected = true;
  }

  cachedServices = { app, auth, db };
  return cachedServices;
}

/** Chỉ dùng cho kiểm thử đơn vị để đặt lại cache giữa các test case. */
export function __resetFirebaseServicesForTests(): void {
  cachedServices = null;
  emulatorsConnected = false;
}
