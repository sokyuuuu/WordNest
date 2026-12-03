import {
  onIdTokenChanged,
  signInWithEmailAndPassword,
  signOut as firebaseSignOut,
  type Auth,
  type User,
} from 'firebase/auth';
import { FirebaseError } from 'firebase/app';

export interface AdminUserSession {
  uid: string;
  email: string;
  displayName: string | null;
  isDemo: boolean;
}

export class NotAdminError extends Error {
  constructor() {
    super('Tài khoản này không có quyền admin. Vui lòng liên hệ quản trị viên.');
    this.name = 'NotAdminError';
  }
}

export async function verifyAdminClaim(user: User, forceRefresh = true): Promise<boolean> {
  const tokenResult = await user.getIdTokenResult(forceRefresh);
  return tokenResult.claims?.admin === true;
}

export async function signInAdmin(
  auth: Auth,
  email: string,
  password: string,
): Promise<AdminUserSession> {
  const credential = await signInWithEmailAndPassword(auth, email.trim(), password);
  const isAdmin = await verifyAdminClaim(credential.user, true);

  if (!isAdmin) {
    await firebaseSignOut(auth);
    throw new NotAdminError();
  }

  return {
    uid: credential.user.uid,
    email: credential.user.email ?? email.trim(),
    displayName: credential.user.displayName,
    isDemo: false,
  };
}

export async function signOutAdmin(auth: Auth): Promise<void> {
  await firebaseSignOut(auth);
}

/**
 * Lắng nghe `onIdTokenChanged` với cơ chế chống kết quả trễ (`disposed` + `generation`).
 * - Đánh giá lại custom claim `admin === true` mỗi lần token thay đổi (không cache quyền vĩnh viễn theo uid).
 * - Khi hủy đăng ký (unmount / logout / chuyển Xem thử), mọi callback cũ còn đang chờ sẽ bị bỏ qua.
 */
export function subscribeAdminSession(
  auth: Auth,
  onChange: (session: AdminUserSession | null, rejectedNonAdmin: boolean) => void,
  onError?: (message: string) => void,
): () => void {
  let disposed = false;
  let generation = 0;

  const unsubscribe = onIdTokenChanged(auth, (user) => {
    const currentGen = ++generation;

    if (!user) {
      if (!disposed && currentGen === generation) {
        onChange(null, false);
      }
      return;
    }

    void (async () => {
      try {
        const isAdmin = await verifyAdminClaim(user, false);
        if (disposed || currentGen !== generation) return;

        if (!isAdmin) {
          await firebaseSignOut(auth).catch(() => {});
          if (disposed || currentGen !== generation) return;
          onChange(null, true);
          return;
        }

        onChange(
          {
            uid: user.uid,
            email: user.email ?? user.uid,
            displayName: user.displayName,
            isDemo: false,
          },
          false,
        );
      } catch (err) {
        if (disposed || currentGen !== generation) return;
        onError?.(mapAuthErrorMessage(err));
        onChange(null, false);
      }
    })();
  });

  return () => {
    disposed = true;
    generation += 1;
    unsubscribe();
  };
}

export function mapAuthErrorMessage(error: unknown): string {
  if (error instanceof NotAdminError) {
    return error.message;
  }
  if (error instanceof FirebaseError) {
    switch (error.code) {
      case 'auth/invalid-credential':
      case 'auth/wrong-password':
      case 'auth/user-not-found':
      case 'auth/invalid-email':
        return 'Email hoặc mật khẩu không đúng. Vui lòng kiểm tra lại.';
      case 'auth/user-disabled':
        return 'Tài khoản này đã bị vô hiệu hóa.';
      case 'auth/too-many-requests':
        return 'Đăng nhập sai quá nhiều lần. Vui lòng thử lại sau ít phút.';
      case 'auth/network-request-failed':
        return 'Không thể kết nối máy chủ Firebase. Kiểm tra kết nối mạng và thử lại.';
      case 'auth/api-key-not-valid.-please-pass-a-valid-api-key.':
      case 'auth/invalid-api-key':
        return 'Cấu hình Firebase Web SDK (VITE_FIREBASE_API_KEY) chưa hợp lệ.';
      default:
        return `Đăng nhập thất bại (${error.code}). Vui lòng thử lại.`;
    }
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return 'Đăng nhập thất bại. Vui lòng thử lại.';
}
