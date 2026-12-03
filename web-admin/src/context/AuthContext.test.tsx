import { StrictMode } from 'react';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';

type TokenCallback = (user: FakeFirebaseUser | null) => void;

interface FakeFirebaseUser {
  uid: string;
  email: string;
  displayName: string | null;
  getIdTokenResult: ReturnType<typeof vi.fn>;
}

const fakeAuth = { __name: 'stable-auth' };
const fakeDb = { __name: 'stable-db' };
const fakeServices = { app: {}, auth: fakeAuth, db: fakeDb };

let activeListeners = 0;
let currentTokenCallback: TokenCallback | null = null;
const signOutMock = vi.fn(async () => {});

vi.mock('firebase/auth', () => ({
  onIdTokenChanged: vi.fn((_auth: unknown, cb: TokenCallback) => {
    activeListeners += 1;
    currentTokenCallback = cb;
    return () => {
      activeListeners -= 1;
      if (currentTokenCallback === cb) {
        currentTokenCallback = null;
      }
    };
  }),
  signInWithEmailAndPassword: vi.fn(),
  signOut: () => signOutMock(),
}));

vi.mock('../lib/firebase', () => ({
  getFirebaseServices: () => fakeServices,
  isFirebaseConfigured: true,
  isDevDemoAllowed: true,
}));

import { AuthProvider, useAuth } from './AuthContext';

function AuthProbe() {
  const { session, loading, authError, isDemoMode, enterDemoMode, logout } = useAuth();
  return (
    <div>
      <div data-testid="loading">{String(loading)}</div>
      <div data-testid="demo">{String(isDemoMode)}</div>
      <div data-testid="email">{session?.email ?? 'none'}</div>
      <div data-testid="error">{authError ?? 'none'}</div>
      <button type="button" onClick={enterDemoMode}>
        Demo
      </button>
      <button type="button" onClick={() => void logout()}>
        Logout
      </button>
    </div>
  );
}

describe('AuthContext lifecycle & stability (T019 / SC-001)', () => {
  beforeEach(() => {
    activeListeners = 0;
    currentTokenCallback = null;
    signOutMock.mockClear();
    window.sessionStorage.clear();
  });

  it('maintains at most 1 active listener across rerenders and StrictMode, and cleans up to 0 on unmount', async () => {
    const adminUser: FakeFirebaseUser = {
      uid: 'admin-1',
      email: 'admin@wordnest.app',
      displayName: 'Admin',
      getIdTokenResult: vi.fn(async () => ({ claims: { admin: true } })),
    };

    const { rerender, unmount } = render(
      <StrictMode>
        <AuthProvider>
          <AuthProbe />
        </AuthProvider>
      </StrictMode>,
    );

    expect(activeListeners).toBe(1);

    await act(async () => {
      currentTokenCallback?.(adminUser);
    });

    await waitFor(() => {
      expect(screen.getByTestId('email')).toHaveTextContent('admin@wordnest.app');
      expect(screen.getByTestId('loading')).toHaveTextContent('false');
    });

    // Rerender nhiều lần không tạo thêm listener mới
    rerender(
      <StrictMode>
        <AuthProvider>
          <AuthProbe />
        </AuthProvider>
      </StrictMode>,
    );
    expect(activeListeners).toBe(1);

    unmount();
    expect(activeListeners).toBe(0);
  });

  it('unsubscribes live listener in demo mode (0 active) and ignores late verifyAdminClaim after switching to demo', async () => {
    let resolveClaim!: (v: { claims: { admin: boolean } }) => void;
    const delayedUser: FakeFirebaseUser = {
      uid: 'late-admin',
      email: 'late@wordnest.app',
      displayName: null,
      getIdTokenResult: vi.fn(
        () =>
          new Promise<{ claims: { admin: boolean } }>((resolve) => {
            resolveClaim = resolve;
          }),
      ),
    };

    const user = userEvent.setup();
    render(
      <AuthProvider>
        <AuthProbe />
      </AuthProvider>,
    );

    expect(activeListeners).toBe(1);
    act(() => {
      currentTokenCallback?.(delayedUser);
    });

    // Chuyển sang Xem thử trước khi verifyAdminClaim kịp resolve
    await user.click(screen.getByText('Demo'));
    expect(activeListeners).toBe(0);
    expect(screen.getByTestId('demo')).toHaveTextContent('true');

    // Promise cũ resolve muộn KHÔNG được ghi đè trạng thái demo
    await act(async () => {
      resolveClaim({ claims: { admin: true } });
    });
    expect(screen.getByTestId('demo')).toHaveTextContent('true');
    expect(screen.getByTestId('email')).toHaveTextContent('admin@wordnest.app');
  });

  it('re-evaluates admin claim on token refresh and signs out when admin claim is revoked', async () => {
    const getIdTokenResult = vi
      .fn()
      .mockResolvedValueOnce({ claims: { admin: true } })
      .mockResolvedValueOnce({ claims: { admin: false } });

    const rotatingUser: FakeFirebaseUser = {
      uid: 'admin-rot',
      email: 'rot@wordnest.app',
      displayName: null,
      getIdTokenResult,
    };

    render(
      <AuthProvider>
        <AuthProbe />
      </AuthProvider>,
    );

    await act(async () => {
      currentTokenCallback?.(rotatingUser);
    });
    await waitFor(() => expect(screen.getByTestId('email')).toHaveTextContent('rot@wordnest.app'));

    // Token đổi với claim admin bị gỡ -> tự signOut và báo lỗi quyền
    await act(async () => {
      currentTokenCallback?.(rotatingUser);
    });

    await waitFor(() => {
      expect(signOutMock).toHaveBeenCalledTimes(1);
      expect(screen.getByTestId('email')).toHaveTextContent('none');
      expect(screen.getByTestId('error')).toHaveTextContent('không có quyền admin');
    });
  });

  it('ends loading and surfaces error when getIdTokenResult rejects (never hangs)', async () => {
    const failingUser: FakeFirebaseUser = {
      uid: 'broken-1',
      email: 'broken@wordnest.app',
      displayName: null,
      getIdTokenResult: vi.fn(async () => {
        throw new Error('Token network error');
      }),
    };

    render(
      <AuthProvider>
        <AuthProbe />
      </AuthProvider>,
    );

    await act(async () => {
      currentTokenCallback?.(failingUser);
    });

    await waitFor(() => {
      expect(screen.getByTestId('loading')).toHaveTextContent('false');
      expect(screen.getByTestId('email')).toHaveTextContent('none');
      expect(screen.getByTestId('error')).toHaveTextContent('Token network error');
    });
  });
});
