import { defineConfig, loadEnv, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';

export interface BuildEnvManifest {
  mode: string;
  projectId: string;
  authDomain: string;
  useEmulators: boolean;
  hasApiKey: boolean;
  hasAppId: boolean;
  builtAt: string;
}

function createBuildEnvManifestPlugin(manifest: BuildEnvManifest): Plugin {
  return {
    name: 'wordnest-build-env-manifest',
    apply: 'build',
    generateBundle() {
      this.emitFile({
        type: 'asset',
        fileName: 'build-env-manifest.json',
        source: `${JSON.stringify(manifest, null, 2)}\n`,
      });
    },
  };
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_');
  const projectId = (env.VITE_FIREBASE_PROJECT_ID ?? 'wordnest-10964').trim();
  const authDomain = (env.VITE_FIREBASE_AUTH_DOMAIN ?? 'wordnest-10964.firebaseapp.com').trim();
  const useEmulators = String(env.VITE_USE_EMULATORS ?? '').toLowerCase() === 'true';

  // Manifest chỉ chứa thông tin công khai (FR-005), tuyệt đối không ghi raw apiKey/appId hay .env.
  const manifest: BuildEnvManifest = {
    mode,
    projectId,
    authDomain,
    useEmulators,
    hasApiKey: Boolean((env.VITE_FIREBASE_API_KEY ?? '').trim()),
    hasAppId: Boolean((env.VITE_FIREBASE_APP_ID ?? '').trim()),
    builtAt: new Date().toISOString(),
  };

  return {
    plugins: [react(), createBuildEnvManifestPlugin(manifest)],
    server: {
      port: 5173,
      host: '127.0.0.1',
    },
    build: {
      rollupOptions: {
        output: {
          manualChunks: {
            react: ['react', 'react-dom', 'react-router-dom'],
            firebase: ['firebase/app', 'firebase/auth', 'firebase/firestore'],
          },
        },
      },
    },
  };
});
