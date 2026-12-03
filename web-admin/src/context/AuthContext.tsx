import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { getFirebaseServices, isDevDemoAllowed, isFirebaseConfigured } from '../lib/firebase';
import {
  mapAuthErrorMessage,
  signInAdmin,
  signOutAdmin,
  subscribeAdminSession,
  type AdminUserSession,
} from '../services/authService';

interface AuthContextValue {
  session: AdminUserSession | null;
  loading: boolean;
  authReady: boolean;
  isDemoMode: boolean;
  authError: string | null;
  isConfigured: boolean;
  canUseDemo: boolean;
  login: (email: string, password: string) => Promise<void>;
  enterDemoMode: () => void;
  logout: () => Promise<void>;
  clearError: () => void;
}

const DEMO_STORAGE_KEY = 'wordnest_admin_dev_demo';

const DEMO_SESSION: AdminUserSession = {
  uid: 'demo-admin-uid',
  email: 'admin@wordnest.app',
  displayName: 'Quản trị viên (Xem thử)',
  isDemo: true,
};

function readInitialDemoMode(): boolean {
  return (
    isDevDemoAllowed &&
    typeof window !== 'undefined' &&
    window.sessionStorage.getItem(DEMO_STORAGE_KEY) === '1'
  );
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const services = getFirebaseServices();
  const auth = services?.auth ?? null;

  const [demoMode, setDemoMode] = useState<boolean>(readInitialDemoMode);
  const [liveSession, setLiveSession] = useState<AdminUserSession | null>(null);
  const [loading, setLoading] = useState<boolean>(() => Boolean(auth) && !readInitialDemoMode());
  const [authError, setAuthError] = useState<string | null>(null);

  const actionGenRef = useRef(0);

  // Tách hẳn `demoMode` khỏi `liveSession` và chỉ phụ thuộc `auth` ổn định + `demoMode`:
  // - Chế độ thật: tối đa 1 listener `onIdTokenChanged` còn hoạt động.
  // - Chế độ Xem thử hoặc chưa cấu hình: 0 listener, `loading` kết thúc ngay.
  useEffect(() => {
    if (!auth || demoMode) {
      setLoading(false);
      return;
    }

    let active = true;
    setLoading(true);

    const unsubscribe = subscribeAdminSession(
      auth,
      (nextSession, rejectedNonAdmin) => {
        if (!active) return;
        setLiveSession(nextSession);
        if (rejectedNonAdmin) {
          setAuthError('Tài khoản này không có quyền admin. Vui lòng liên hệ quản trị viên.');
        }
        setLoading(false);
      },
      (errorMessage) => {
        if (!active) return;
        setAuthError(errorMessage);
        setLoading(false);
      },
    );

    return () => {
      active = false;
      unsubscribe();
    };
  }, [auth, demoMode]);

  const login = useCallback(
    async (email: string, password: string) => {
      setAuthError(null);
      if (!auth) {
        setAuthError(
          'Chưa cấu hình Firebase Web SDK trong file web-admin/.env.local (VITE_FIREBASE_API_KEY, VITE_FIREBASE_APP_ID).',
        );
        return;
      }
      const myGen = ++actionGenRef.current;
      try {
        const nextSession = await signInAdmin(auth, email, password);
        if (myGen !== actionGenRef.current) return;
        if (typeof window !== 'undefined') {
          window.sessionStorage.removeItem(DEMO_STORAGE_KEY);
        }
        setDemoMode(false);
        setLiveSession(nextSession);
      } catch (error) {
        if (myGen !== actionGenRef.current) return;
        setAuthError(mapAuthErrorMessage(error));
        throw error;
      }
    },
    [auth],
  );

  const enterDemoMode = useCallback(() => {
    if (!isDevDemoAllowed) return;
    actionGenRef.current += 1;
    setAuthError(null);
    if (typeof window !== 'undefined') {
      window.sessionStorage.setItem(DEMO_STORAGE_KEY, '1');
    }
    setLiveSession(null);
    setDemoMode(true);
    setLoading(false);
  }, []);

  const logout = useCallback(async () => {
    actionGenRef.current += 1;
    setAuthError(null);
    if (typeof window !== 'undefined') {
      window.sessionStorage.removeItem(DEMO_STORAGE_KEY);
    }
    if (demoMode) {
      setDemoMode(false);
      setLiveSession(null);
      return;
    }
    setLiveSession(null);
    if (auth) {
      await signOutAdmin(auth);
    }
  }, [auth, demoMode]);

  const clearError = useCallback(() => setAuthError(null), []);

  const session = demoMode ? DEMO_SESSION : liveSession;

  const value = useMemo<AuthContextValue>(
    () => ({
      session,
      loading,
      authReady: !loading,
      isDemoMode: demoMode,
      authError,
      isConfigured: isFirebaseConfigured,
      canUseDemo: isDevDemoAllowed,
      login,
      enterDemoMode,
      logout,
      clearError,
    }),
    [session, loading, demoMode, authError, login, enterDemoMode, logout, clearError],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
