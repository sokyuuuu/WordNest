import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const initializeAppMock = vi.fn(() => ({ name: '[DEFAULT]' }));
const getAppsMock = vi.fn<() => unknown[]>(() => []);
const getAuthMock = vi.fn(() => ({ __type: 'auth' }));
const connectAuthEmulatorMock = vi.fn();
const getFirestoreMock = vi.fn(() => ({ __type: 'firestore' }));
const connectFirestoreEmulatorMock = vi.fn();

vi.mock('firebase/app', () => ({
  initializeApp: initializeAppMock,
  getApps: getAppsMock,
}));

vi.mock('firebase/auth', () => ({
  getAuth: getAuthMock,
  connectAuthEmulator: connectAuthEmulatorMock,
}));

vi.mock('firebase/firestore', () => ({
  getFirestore: getFirestoreMock,
  connectFirestoreEmulator: connectFirestoreEmulatorMock,
}));

describe('firebase singleton services (T018 / SC-001)', () => {
  beforeEach(() => {
    vi.resetModules();
    vi.clearAllMocks();
    getAppsMock.mockReturnValue([]);
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('returns the exact same cachedServices reference and initializes SDK only once', async () => {
    vi.stubEnv('VITE_FIREBASE_PROJECT_ID', 'wordnest-10964');
    vi.stubEnv('VITE_FIREBASE_API_KEY', 'public-api-key');
    vi.stubEnv('VITE_FIREBASE_APP_ID', '1:807419825300:web:abc');
    vi.stubEnv('VITE_USE_EMULATORS', 'false');

    const mod = await import('./firebase');
    mod.__resetFirebaseServicesForTests();

    const first = mod.getFirebaseServices();
    const second = mod.getFirebaseServices();
    const third = mod.getFirebaseServices();

    expect(first).not.toBeNull();
    expect(second).toBe(first);
    expect(third).toBe(first);
    expect(initializeAppMock).toHaveBeenCalledTimes(1);
    expect(getAuthMock).toHaveBeenCalledTimes(1);
    expect(getFirestoreMock).toHaveBeenCalledTimes(1);
    expect(connectAuthEmulatorMock).not.toHaveBeenCalled();
    expect(connectFirestoreEmulatorMock).not.toHaveBeenCalled();
  });

  it('connects Auth and Firestore emulators once when VITE_USE_EMULATORS=true', async () => {
    vi.stubEnv('VITE_FIREBASE_PROJECT_ID', 'demo-wordnest');
    vi.stubEnv('VITE_FIREBASE_API_KEY', '');
    vi.stubEnv('VITE_FIREBASE_APP_ID', '');
    vi.stubEnv('VITE_USE_EMULATORS', 'true');

    const mod = await import('./firebase');
    mod.__resetFirebaseServicesForTests();

    const first = mod.getFirebaseServices();
    const second = mod.getFirebaseServices();

    expect(first).not.toBeNull();
    expect(second).toBe(first);
    expect(connectAuthEmulatorMock).toHaveBeenCalledTimes(1);
    expect(connectFirestoreEmulatorMock).toHaveBeenCalledTimes(1);
  });

  it('returns null without initializing SDK when config is missing and emulator is off', async () => {
    vi.stubEnv('VITE_FIREBASE_PROJECT_ID', 'wordnest-10964');
    vi.stubEnv('VITE_FIREBASE_API_KEY', '');
    vi.stubEnv('VITE_FIREBASE_APP_ID', '');
    vi.stubEnv('VITE_USE_EMULATORS', 'false');

    const mod = await import('./firebase');
    mod.__resetFirebaseServicesForTests();

    expect(mod.isFirebaseConfigured).toBe(false);
    expect(mod.getFirebaseServices()).toBeNull();
    expect(initializeAppMock).not.toHaveBeenCalled();
  });
});
