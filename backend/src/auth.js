import crypto from 'node:crypto';

function timingSafeMatch(a, b) {
  const bufA = Buffer.from(String(a ?? ''), 'utf8');
  const bufB = Buffer.from(String(b ?? ''), 'utf8');
  if (bufA.length !== bufB.length) {
    // Compare against dummy buffer to keep constant-time behavior
    crypto.timingSafeEqual(bufA, bufA);
    return false;
  }
  return crypto.timingSafeEqual(bufA, bufB);
}

export function verifyAdminCredentials(config, username, password) {
  const userOk = timingSafeMatch(username, config.adminUsername);
  const passOk = timingSafeMatch(password, config.adminPassword);
  return userOk && passOk;
}

export function issueToken(config, payload = {}) {
  const data = {
    sub: config.adminUsername,
    role: 'admin',
    iat: Date.now(),
    exp: Date.now() + config.tokenTtlMs,
    ...payload
  };
  const encoded = Buffer.from(JSON.stringify(data)).toString('base64url');
  const sig = crypto
    .createHmac('sha256', config.tokenSecret)
    .update(encoded)
    .digest('base64url');
  return `${encoded}.${sig}`;
}

export function verifyToken(config, token) {
  if (!token || typeof token !== 'string') return null;
  const parts = token.split('.');
  if (parts.length !== 2) return null;
  const [encoded, sig] = parts;
  const expectedSig = crypto
    .createHmac('sha256', config.tokenSecret)
    .update(encoded)
    .digest('base64url');
  if (!timingSafeMatch(sig, expectedSig)) return null;

  try {
    const parsed = JSON.parse(Buffer.from(encoded, 'base64url').toString('utf8'));
    if (!parsed.exp || Date.now() > parsed.exp) return null;
    if (parsed.role !== 'admin') return null;
    return parsed;
  } catch {
    return null;
  }
}

export function requireAdmin(config) {
  return (req, res, next) => {
    const authHeader = req.headers.authorization || '';
    const token = authHeader.startsWith('Bearer ') ? authHeader.slice(7).trim() : '';
    const claims = verifyToken(config, token);
    if (!claims) {
      return res.status(401).json({ error: 'Unauthorized: valid single-admin token required' });
    }
    req.admin = claims;
    next();
  };
}
