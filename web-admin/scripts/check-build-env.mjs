#!/usr/bin/env node
/**
 * Xác minh manifest môi trường bản phân phối (FR-005 / T027–T028):
 * So khớp `dist/build-env-manifest.json` với môi trường Vite hiệu lực theo mode
 * (process.env > .env.<mode>.local > .env.<mode> > .env.local > .env).
 * Tuyệt đối không in giá trị bí mật hay nội dung raw của .env ra stdout/stderr.
 */
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

function parseDotEnvFile(filePath) {
  if (!existsSync(filePath)) return {};
  const result = {};
  const content = readFileSync(filePath, 'utf8');
  for (const rawLine of content.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const eqIdx = line.indexOf('=');
    if (eqIdx <= 0) continue;
    const key = line.slice(0, eqIdx).trim();
    let value = line.slice(eqIdx + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    result[key] = value;
  }
  return result;
}

/**
 * Nạp biến công khai `VITE_*` đúng thứ tự ưu tiên của Vite `loadEnv`.
 */
export function resolveEffectiveVitePublicEnv(envDir, mode, processEnv = process.env) {
  const filesInAscendingPriority = [
    '.env',
    '.env.local',
    `.env.${mode}`,
    `.env.${mode}.local`,
  ];

  const merged = {};
  for (const fileName of filesInAscendingPriority) {
    Object.assign(merged, parseDotEnvFile(path.join(envDir, fileName)));
  }

  for (const [k, v] of Object.entries(processEnv)) {
    if (k.startsWith('VITE_') && typeof v === 'string') {
      merged[k] = v;
    }
  }

  return {
    projectId: (merged.VITE_FIREBASE_PROJECT_ID ?? 'wordnest-10964').trim(),
    authDomain: (merged.VITE_FIREBASE_AUTH_DOMAIN ?? 'wordnest-10964.firebaseapp.com').trim(),
    useEmulators: String(merged.VITE_USE_EMULATORS ?? '').toLowerCase() === 'true',
    hasApiKey: Boolean((merged.VITE_FIREBASE_API_KEY ?? '').trim()),
    hasAppId: Boolean((merged.VITE_FIREBASE_APP_ID ?? '').trim()),
  };
}

export function verifyBuildEnvManifest({
  manifest,
  expectedMode,
  expectedProjectId,
  expectedUseEmulators,
  requirePublicCredentials = expectedMode === 'production' && !expectedUseEmulators,
}) {
  const errors = [];

  if (!manifest || typeof manifest !== 'object') {
    return {
      ok: false,
      errors: ['Không đọc được đối tượng build-env-manifest.json hợp lệ.'],
    };
  }

  if (manifest.mode !== expectedMode) {
    errors.push(
      `Sai mode build: manifest là "${String(manifest.mode)}", kỳ vọng "${expectedMode}".`,
    );
  }

  if (manifest.projectId !== expectedProjectId) {
    errors.push(
      `Sai Firebase projectId: manifest là "${String(manifest.projectId)}", kỳ vọng "${expectedProjectId}".`,
    );
  }

  if (Boolean(manifest.useEmulators) !== Boolean(expectedUseEmulators)) {
    errors.push(
      `Sai cờ useEmulators: manifest là ${String(manifest.useEmulators)}, kỳ vọng ${String(expectedUseEmulators)}.`,
    );
  }

  if (expectedMode === 'production' && manifest.useEmulators === true && !expectedUseEmulators) {
    errors.push('Bản build production không được bật VITE_USE_EMULATORS=true.');
  }

  if (requirePublicCredentials) {
    if (!manifest.hasApiKey) {
      errors.push('Bản build phát hành thiếu VITE_FIREBASE_API_KEY.');
    }
    if (!manifest.hasAppId) {
      errors.push('Bản build phát hành thiếu VITE_FIREBASE_APP_ID.');
    }
  }

  // Kiểm tra bảo vệ: manifest tuyệt đối không chứa trường bí mật
  const forbiddenKeys = ['apiKey', 'VITE_FIREBASE_API_KEY', 'appId', 'privateKey', 'serviceAccount'];
  for (const key of forbiddenKeys) {
    if (key in manifest) {
      errors.push(`Manifest chứa trường không được phép công khai: "${key}".`);
    }
  }

  return { ok: errors.length === 0, errors };
}

function parseArgs(argv) {
  const opts = {
    mode: 'production',
    projectId: null,
    useEmulators: null,
    manifestPath: null,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--mode' && argv[i + 1]) {
      opts.mode = argv[++i];
    } else if (arg === '--project' && argv[i + 1]) {
      opts.projectId = argv[++i];
    } else if (arg === '--emulators' && argv[i + 1]) {
      opts.useEmulators = argv[++i].toLowerCase() === 'true';
    } else if (arg === '--manifest' && argv[i + 1]) {
      opts.manifestPath = argv[++i];
    }
  }
  return opts;
}

const isDirectExecution =
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url));

if (isDirectExecution) {
  const __dirname = path.dirname(fileURLToPath(import.meta.url));
  const webAdminRoot = path.resolve(__dirname, '..');
  const opts = parseArgs(process.argv.slice(2));
  const manifestPath = opts.manifestPath
    ? path.resolve(opts.manifestPath)
    : path.join(webAdminRoot, 'dist', 'build-env-manifest.json');

  if (!existsSync(manifestPath)) {
    console.error(
      `[verify:env] Không tìm thấy manifest tại ${manifestPath}. Hãy chạy "npm run build" trước.`,
    );
    process.exit(1);
  }

  let manifest;
  try {
    manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
  } catch {
    console.error(`[verify:env] File manifest không phải JSON hợp lệ: ${manifestPath}`);
    process.exit(1);
  }

  const effective = resolveEffectiveVitePublicEnv(webAdminRoot, opts.mode, process.env);
  const expectedProjectId = opts.projectId ?? effective.projectId;
  const expectedUseEmulators = opts.useEmulators ?? effective.useEmulators;

  const result = verifyBuildEnvManifest({
    manifest,
    expectedMode: opts.mode,
    expectedProjectId,
    expectedUseEmulators,
  });

  if (!result.ok) {
    console.error('[verify:env] KIỂM TRA MÔI TRƯỜNG BUILD THẤT BẠI:');
    for (const msg of result.errors) {
      console.error(`  - ${msg}`);
    }
    process.exit(1);
  }

  console.log(
    `[verify:env] OK — mode=${manifest.mode}, projectId=${manifest.projectId}, useEmulators=${manifest.useEmulators}, hasApiKey=${manifest.hasApiKey}, hasAppId=${manifest.hasAppId}`,
  );
}
