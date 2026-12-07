import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, '..');

function loadLocalEnvOnce() {
  const envPath = path.join(rootDir, '.env');
  if (fs.existsSync(envPath) && typeof process.loadEnvFile === 'function') {
    try {
      process.loadEnvFile(envPath);
    } catch {
      // Ignore if already loaded or malformed
    }
  }
}

export function loadConfig(overrides = {}) {
  loadLocalEnvOnce();

  const isProd = process.env.NODE_ENV === 'production';

  const adminUsername =
    overrides.adminUsername || process.env.ADMIN_USERNAME || 'admin';

  let adminPassword = overrides.adminPassword || process.env.ADMIN_PASSWORD || '';
  let generatedDevCredentials = false;

  if (!adminPassword) {
    if (isProd) {
      throw new Error('ADMIN_PASSWORD environment variable must be set in production.');
    }
    adminPassword = crypto.randomBytes(9).toString('base64url');
    generatedDevCredentials = true;
  }

  let smsCommandPin = overrides.smsCommandPin || process.env.SMS_COMMAND_PIN || '';
  if (!smsCommandPin) {
    if (isProd) {
      throw new Error('SMS_COMMAND_PIN environment variable must be set in production.');
    }
    smsCommandPin = String(crypto.randomInt(100000, 999999));
    generatedDevCredentials = true;
  }

  const secret =
    overrides.tokenSecret ||
    process.env.TOKEN_SECRET ||
    crypto.randomBytes(32).toString('hex');

  return {
    port: Number(overrides.port ?? process.env.PORT ?? 3000),
    adminUsername,
    adminPassword,
    smsCommandPin,
    generatedDevCredentials,
    tokenSecret: secret,
    tokenTtlMs: Number(overrides.tokenTtlMs ?? 30 * 24 * 60 * 60 * 1000),
    dataFile: overrides.dataFile || process.env.DATA_FILE || path.join(rootDir, 'data', 'store.json')
  };
}
