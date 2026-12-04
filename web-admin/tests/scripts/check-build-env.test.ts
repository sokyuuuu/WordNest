import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import {
  resolveEffectiveVitePublicEnv,
  verifyBuildEnvManifest,
} from '../../scripts/check-build-env.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const SCRIPT_PATH = path.resolve(__dirname, '../../scripts/check-build-env.mjs');

describe('check-build-env manifest verification (T028)', () => {
  it('passes when manifest matches expected production environment and public metadata', () => {
    const res = verifyBuildEnvManifest({
      manifest: {
        mode: 'production',
        projectId: 'wordnest-10964',
        authDomain: 'wordnest-10964.firebaseapp.com',
        useEmulators: false,
        hasApiKey: true,
        hasAppId: true,
        builtAt: '2026-12-03T00:00:00Z',
      },
      expectedMode: 'production',
      expectedProjectId: 'wordnest-10964',
      expectedUseEmulators: false,
    });
    expect(res.ok).toBe(true);
    expect(res.errors).toEqual([]);
  });

  it('fails on wrong projectId, wrong mode, leftover emulator flag, or leaked secret keys', () => {
    const mismatch = verifyBuildEnvManifest({
      manifest: {
        mode: 'production',
        projectId: 'demo-wordnest',
        useEmulators: true,
        hasApiKey: false,
        hasAppId: false,
        apiKey: 'should-never-be-here',
      },
      expectedMode: 'production',
      expectedProjectId: 'wordnest-10964',
      expectedUseEmulators: false,
    });
    expect(mismatch.ok).toBe(false);
    expect(mismatch.errors.some((e) => e.includes('projectId'))).toBe(true);
    expect(mismatch.errors.some((e) => e.includes('useEmulators'))).toBe(true);
    expect(mismatch.errors.some((e) => e.includes('VITE_FIREBASE_API_KEY'))).toBe(true);
    expect(mismatch.errors.some((e) => e.includes('apiKey'))).toBe(true);
  });

  it('applies Vite env precedence correctly without exposing raw key values', () => {
    const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'wn-env-test-'));
    try {
      writeFileSync(path.join(tmpDir, '.env'), 'VITE_FIREBASE_PROJECT_ID=base-proj\nVITE_USE_EMULATORS=false\n');
      writeFileSync(
        path.join(tmpDir, '.env.production.local'),
        'VITE_FIREBASE_PROJECT_ID=prod-local-proj\nVITE_FIREBASE_API_KEY=secret-fixture-key\nVITE_FIREBASE_APP_ID=1:1:web:1\n',
      );
      const resolved = resolveEffectiveVitePublicEnv(tmpDir, 'production', {
        VITE_FIREBASE_PROJECT_ID: 'override-proj',
      });
      expect(resolved.projectId).toBe('override-proj');
      expect(resolved.hasApiKey).toBe(true);
      expect(resolved.hasAppId).toBe(true);
      expect(JSON.stringify(resolved)).not.toContain('secret-fixture-key');
    } finally {
      rmSync(tmpDir, { recursive: true, force: true });
    }
  });

  it('exits non-zero via CLI on mismatched fixture and exits 0 on valid emulator manifest without printing secrets', () => {
    const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'wn-manifest-cli-'));
    try {
      const okManifest = path.join(tmpDir, 'ok.json');
      writeFileSync(
        okManifest,
        JSON.stringify({
          mode: 'production',
          projectId: 'demo-wordnest',
          authDomain: 'demo-wordnest.firebaseapp.com',
          useEmulators: true,
          hasApiKey: false,
          hasAppId: false,
          builtAt: '2026-12-03T00:00:00Z',
        }),
      );

      const stdout = execFileSync(
        process.execPath,
        [SCRIPT_PATH, '--mode', 'production', '--project', 'demo-wordnest', '--emulators', 'true', '--manifest', okManifest],
        {
          encoding: 'utf8',
          env: {
            ...process.env,
            VITE_FIREBASE_API_KEY: 'DO-NOT-PRINT-THIS-KEY',
          },
        },
      );
      expect(stdout).toContain('OK');
      expect(stdout).not.toContain('DO-NOT-PRINT-THIS-KEY');

      let failedExitCode = 0;
      try {
        execFileSync(
          process.execPath,
          [SCRIPT_PATH, '--mode', 'production', '--project', 'wordnest-10964', '--emulators', 'false', '--manifest', okManifest],
          { encoding: 'utf8', stdio: 'pipe' },
        );
      } catch (err) {
        failedExitCode = (err as { status?: number }).status ?? 1;
      }
      expect(failedExitCode).not.toBe(0);
    } finally {
      rmSync(tmpDir, { recursive: true, force: true });
    }
  });
});
