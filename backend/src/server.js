import http from 'node:http';
import express from 'express';
import { WebSocketServer } from 'ws';
import { loadConfig } from './config.js';
import { DeviceStore } from './store.js';
import { issueToken, requireAdmin, verifyAdminCredentials, verifyToken } from './auth.js';

export function createLocateGuardServer(configOverrides = {}) {
  const config = loadConfig(configOverrides);
  const store = new DeviceStore(config.dataFile);
  const app = express();
  app.use(express.json());

  const trackerSockets = new Map();
  const controllerSockets = new Set();

  function broadcastToControllers(event, data) {
    const msg = JSON.stringify({ event, data });
    for (const ws of controllerSockets) {
      if (ws.readyState === ws.OPEN) {
        ws.send(msg);
      }
    }
  }

  function enrichDevice(device) {
    return {
      ...device,
      online: trackerSockets.has(device.deviceId),
      smsLocateCommand: `LG LOCATE ${config.smsCommandPin}`
    };
  }

  app.get('/health', (_req, res) => {
    res.json({ ok: true, service: 'locateguard-backend', timestamp: Date.now() });
  });

  app.post('/api/auth/login', (req, res) => {
    const { username, password } = req.body || {};
    if (!verifyAdminCredentials(config, username, password)) {
      return res.status(401).json({ error: 'Invalid admin credentials' });
    }
    const token = issueToken(config);
    return res.json({
      token,
      admin: { username: config.adminUsername },
      smsPin: config.smsCommandPin
    });
  });

  const adminGuard = requireAdmin(config);

  app.get('/api/devices', adminGuard, (_req, res) => {
    const devices = store.listDevices().map(enrichDevice);
    res.json({ devices });
  });

  app.post('/api/devices/register', adminGuard, (req, res) => {
    try {
      const device = store.upsertDevice(req.body || {});
      const enriched = enrichDevice(device);
      broadcastToControllers('device_update', enriched);
      res.json({ device: enriched });
    } catch (err) {
      res.status(400).json({ error: err.message });
    }
  });

  const ALLOWED_COMMANDS = new Set([
    'ENABLE_LOCATION_AND_REPORT',
    'DISABLE_LOCATION',
    'ENABLE_INTERNET',
    'DISABLE_INTERNET',
    'COLLECT_DEVICE_INFO'
  ]);

  function dispatchDeviceCommand(deviceId, type, payload = {}) {
    const device = store.getDevice(deviceId);
    if (!device) return { error: 'Device not found', status: 404 };

    const command = store.enqueueCommand(deviceId, type, {
      ...payload,
      requestedAt: Date.now()
    });

    const ws = trackerSockets.get(deviceId);
    let deliveredViaWs = false;
    if (ws && ws.readyState === ws.OPEN) {
      ws.send(JSON.stringify({ event: 'command', data: command }));
      deliveredViaWs = true;
    }

    broadcastToControllers('command_queued', { deviceId, command, deliveredViaWs });

    const smsMap = {
      ENABLE_LOCATION_AND_REPORT: `LG LOC ON ${config.smsCommandPin}`,
      DISABLE_LOCATION: `LG LOC OFF ${config.smsCommandPin}`,
      ENABLE_INTERNET: `LG NET ON ${config.smsCommandPin}`,
      DISABLE_INTERNET: `LG NET OFF ${config.smsCommandPin}`,
      COLLECT_DEVICE_INFO: `LG INFO ${config.smsCommandPin}`
    };

    return {
      status: 200,
      body: {
        command,
        deliveredViaWs,
        smsFallbackCommand: smsMap[type] || `LG LOCATE ${config.smsCommandPin}`,
        targetPhoneNumber: device.phoneNumber || null
      }
    };
  }

  app.post('/api/devices/:deviceId/locate', adminGuard, (req, res) => {
    const out = dispatchDeviceCommand(req.params.deviceId, 'ENABLE_LOCATION_AND_REPORT', {
      enableWifi: req.body?.enableWifi !== false
    });
    if (out.error) return res.status(out.status).json({ error: out.error });
    res.json(out.body);
  });

  app.post('/api/devices/:deviceId/command', adminGuard, (req, res) => {
    const type = String(req.body?.type || '').trim();
    if (!ALLOWED_COMMANDS.has(type)) {
      return res.status(400).json({ error: `Unsupported command type: ${type}` });
    }
    const out = dispatchDeviceCommand(req.params.deviceId, type, req.body?.payload || {});
    if (out.error) return res.status(out.status).json({ error: out.error });
    res.json(out.body);
  });

  app.get('/api/devices/:deviceId/commands/pending', adminGuard, (req, res) => {
    const commands = store.getPendingCommands(req.params.deviceId);
    res.json({ commands });
  });

  app.post('/api/devices/:deviceId/commands/:commandId/ack', adminGuard, (req, res) => {
    const { deviceId, commandId } = req.params;
    const cmd = store.ackCommand(deviceId, commandId, req.body || {});
    if (!cmd) {
      return res.status(404).json({ error: 'Command not found' });
    }
    broadcastToControllers('command_ack', { deviceId, command: cmd });
    res.json({ command: cmd });
  });

  app.post('/api/devices/:deviceId/location', adminGuard, (req, res) => {
    const { deviceId } = req.params;
    const { latitude, longitude } = req.body || {};
    if (typeof latitude !== 'number' || typeof longitude !== 'number') {
      return res.status(400).json({ error: 'latitude and longitude numbers are required' });
    }

    const { device, location } = store.recordLocation(deviceId, req.body);
    const enriched = enrichDevice(device);
    broadcastToControllers('location_update', { device: enriched, location });
    res.json({ device: enriched, location });
  });

  app.get('/', (_req, res) => {
    res.type('html').send(ADMIN_WEB_HTML);
  });

  const server = http.createServer(app);
  const wss = new WebSocketServer({ server, path: '/ws' });

  wss.on('connection', (ws, req) => {
    const url = new URL(req.url, 'http://localhost');
    const token = url.searchParams.get('token');
    const role = url.searchParams.get('role') || 'controller';
    const deviceId = url.searchParams.get('deviceId') || '';

    const claims = verifyToken(config, token);
    if (!claims) {
      ws.close(4001, 'Unauthorized');
      return;
    }

    if (role === 'tracker' && deviceId) {
      trackerSockets.set(deviceId, ws);
      const existing = store.getDevice(deviceId);
      if (existing) {
        broadcastToControllers('device_update', enrichDevice(existing));
      }

      const pending = store.getPendingCommands(deviceId);
      for (const cmd of pending) {
        ws.send(JSON.stringify({ event: 'command', data: cmd }));
      }

      ws.on('message', (raw) => {
        try {
          const msg = JSON.parse(raw.toString('utf8'));
          if (msg.event === 'heartbeat' && msg.data) {
            const dev = store.upsertDevice({ ...msg.data, deviceId });
            broadcastToControllers('device_update', enrichDevice(dev));
          } else if (msg.event === 'command_ack' && msg.data?.commandId) {
            const acked = store.ackCommand(deviceId, msg.data.commandId, msg.data.result || {});
            if (acked) {
              broadcastToControllers('command_ack', { deviceId, command: acked });
            }
          } else if (msg.event === 'location_report' && msg.data) {
            const { device, location } = store.recordLocation(deviceId, msg.data);
            broadcastToControllers('location_update', {
              device: enrichDevice(device),
              location
            });
          }
        } catch {
          // Ignore malformed frame
        }
      });

      ws.on('close', () => {
        if (trackerSockets.get(deviceId) === ws) {
          trackerSockets.delete(deviceId);
          const dev = store.getDevice(deviceId);
          if (dev) {
            broadcastToControllers('device_update', enrichDevice(dev));
          }
        }
      });
    } else {
      controllerSockets.add(ws);
      ws.on('close', () => {
        controllerSockets.delete(ws);
      });
    }
  });

  return { app, server, wss, config, store };
}

const ADMIN_WEB_HTML = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>LocateGuard — Single Admin Console</title>
  <style>
    :root { color-scheme: dark; font-family: system-ui, -apple-system, sans-serif; }
    body { margin: 0; min-height: 100vh; background: radial-gradient(circle at top, #0c1e3a 0%, #060b16 65%); color: #f8fafc; padding: 20px; }
    .wrap { max-width: 780px; margin: 0 auto; }
    .card { background: rgba(17, 28, 49, 0.92); border: 1px solid #243552; border-radius: 18px; padding: 20px; margin-bottom: 16px; box-shadow: 0 10px 30px rgba(0,0,0,0.35); }
    .hero { border-color: #1e4e79; background: linear-gradient(135deg, #0e223d 0%, #111c31 100%); }
    h1 { margin: 0 0 6px; font-size: 24px; color: #f8fafc; display: flex; align-items: center; gap: 10px; }
    .pill-title { font-size: 11px; background: #0c2d48; color: #38bdf8; border: 1px solid #38bdf8; padding: 3px 10px; border-radius: 999px; }
    .muted { color: #94a3b8; font-size: 13px; }
    input { width: 100%; box-sizing: border-box; padding: 12px 14px; margin: 6px 0 14px; border-radius: 12px; border: 1px solid #243552; background: #0d1526; color: #fff; font-size: 14px; }
    input:focus { outline: 2px solid #38bdf8; border-color: transparent; }
    button { background: linear-gradient(90deg, #0284c7, #2563eb); color: #fff; border: 0; padding: 11px 18px; border-radius: 12px; font-weight: 600; cursor: pointer; font-size: 13px; }
    button.sec { background: #1e293b; border: 1px solid #334155; }
    .badge { display: inline-block; padding: 4px 10px; border-radius: 999px; font-size: 11px; font-weight: 700; }
    .on { background: #064e3b; color: #6ee7b7; border: 1px solid #10b981; }
    .off { background: #7f1d1d; color: #fca5a5; border: 1px solid #ef4444; }
    .row { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
    a { color: #38bdf8; text-decoration: none; font-weight: 600; }
    code { background: #0d1526; border: 1px solid #243552; padding: 3px 8px; border-radius: 6px; color: #38bdf8; }
    .toast { display: none; background: #0c2d48; border: 1px solid #38bdf8; color: #e0f2fe; padding: 12px 16px; border-radius: 12px; margin-bottom: 14px; font-size: 13px; }
    .loc-box { background: #0d1526; border: 1px solid #243552; border-radius: 12px; padding: 10px 12px; margin: 10px 0; font-size: 13px; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card hero">
      <h1>LocateGuard <span class="pill-title">SINGLE ADMIN</span></h1>
      <div class="muted">Remotely turn ON Location on your lost Android phone and view live GPS coordinates.</div>
    </div>

    <div id="toast" class="toast"></div>

    <div id="loginBox" class="card">
      <h3 style="margin-top:0;">Admin Sign In</h3>
      <label class="muted">Username</label>
      <input id="user" value="admin" />
      <label class="muted">Password</label>
      <input id="pass" type="password" placeholder="Admin password" />
      <button onclick="login()">Sign In</button>
      <div id="loginErr" class="muted" style="color:#fca5a5;margin-top:10px;"></div>
    </div>

    <div id="dashBox" style="display:none;">
      <div class="row" style="margin-bottom:14px;">
        <span class="muted">Admin: <strong>admin</strong> &nbsp;|&nbsp; SMS Trigger: <code id="smsCmd"></code></span>
        <div style="display:flex;gap:8px;">
          <button class="sec" onclick="loadDevices()">Refresh</button>
          <button class="sec" onclick="logout()">Logout</button>
        </div>
      </div>
      <div id="devices"></div>
    </div>
  </div>
  <script>
    let token = localStorage.getItem('lg_token') || '';
    let smsPin = localStorage.getItem('lg_pin') || '';

    function showToast(msg) {
      const el = document.getElementById('toast');
      el.textContent = msg;
      el.style.display = 'block';
    }

    function logout() {
      localStorage.removeItem('lg_token');
      location.reload();
    }

    async function login() {
      const res = await fetch('/api/auth/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username: document.getElementById('user').value, password: document.getElementById('pass').value })
      });
      const data = await res.json();
      if (!res.ok) { document.getElementById('loginErr').textContent = data.error || 'Login failed'; return; }
      token = data.token; smsPin = data.smsPin;
      localStorage.setItem('lg_token', token);
      localStorage.setItem('lg_pin', smsPin);
      showDash();
    }

    function showDash() {
      document.getElementById('loginBox').style.display = 'none';
      document.getElementById('dashBox').style.display = 'block';
      document.getElementById('smsCmd').textContent = 'LG LOCATE ' + smsPin;
      loadDevices();
      const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
      const ws = new WebSocket(proto + '//' + location.host + '/ws?role=controller&token=' + encodeURIComponent(token));
      ws.onmessage = () => loadDevices();
    }

    async function loadDevices() {
      const res = await fetch('/api/devices', { headers: { Authorization: 'Bearer ' + token } });
      if (res.status === 401) { logout(); return; }
      const { devices } = await res.json();
      const box = document.getElementById('devices');
      if (!devices.length) {
        box.innerHTML = '<div class="card muted">No devices registered yet. Open the LocateGuard Android app (or run npm run sim) and enable protection.</div>';
        return;
      }
      box.innerHTML = devices.map(d => {
        const loc = d.lastLocation;
        const batText = d.batteryLevel != null ? d.batteryLevel + '%' + (d.isCharging ? ' (Charging)' : '') : 'N/A';
        const storageText = d.storageTotalGb ? d.storageFreeGb + '/' + d.storageTotalGb + ' GB free' : 'N/A';
        const ramText = d.ramTotalMb ? d.ramFreeMb + '/' + d.ramTotalMb + ' MB free' : 'N/A';
        return '<div class="card">' +
          '<div class="row"><strong style="font-size:16px;">' + d.name + ' (' + d.model + ')</strong>' +
          '<span class="badge ' + (d.online ? 'on' : 'off') + '">' + (d.online ? 'ONLINE' : 'OFFLINE') + '</span></div>' +
          '<div class="muted" style="margin:8px 0;">Android ' + (d.androidVersion || '?') + ' (API ' + (d.sdkInt || '?') + ')' +
          ' &bull; Carrier: ' + (d.carrier || 'Unknown') +
          ' &bull; Net: ' + (d.networkType || 'NONE') +
          ' &bull; Battery: ' + batText + '</div>' +
          '<div class="muted" style="margin:4px 0 8px;">Location: <strong style="color:' + (d.locationEnabled ? '#6ee7b7' : '#fca5a5') + '">' + (d.locationEnabled ? 'ON' : 'OFF') + '</strong>' +
          ' &bull; Wi-Fi: <strong style="color:' + (d.wifiEnabled ? '#6ee7b7' : '#fca5a5') + '">' + (d.wifiEnabled ? 'ON' : 'OFF') + '</strong>' +
          ' &bull; Mobile Data: <strong style="color:' + (d.mobileDataEnabled ? '#6ee7b7' : '#fca5a5') + '">' + (d.mobileDataEnabled ? 'ON' : 'OFF') + '</strong>' +
          ' &bull; RAM: ' + ramText + ' &bull; Storage: ' + storageText + '</div>' +
          (d.lastStatusNote ? '<div class="muted" style="margin-bottom:8px;color:#38bdf8;">Note: ' + d.lastStatusNote + '</div>' : '') +
          (loc ? '<div class="loc-box">GPS Fix: <code>' + loc.latitude.toFixed(6) + ', ' + loc.longitude.toFixed(6) + '</code> &nbsp; <a target="_blank" href="' + loc.mapsUrl + '">Open in Google Maps &rarr;</a></div>' : '<div class="loc-box muted">No GPS fix reported yet.</div>') +
          '<div style="display:flex;flex-wrap:wrap;gap:8px;margin-top:12px;">' +
          '<button onclick="sendCmd(\\'' + d.deviceId + '\\', \\'ENABLE_LOCATION_AND_REPORT\\')">Location ON</button>' +
          '<button class="sec" onclick="sendCmd(\\'' + d.deviceId + '\\', \\'DISABLE_LOCATION\\')">Location OFF</button>' +
          '<button onclick="sendCmd(\\'' + d.deviceId + '\\', \\'ENABLE_INTERNET\\')">Internet ON</button>' +
          '<button class="sec" onclick="sendCmd(\\'' + d.deviceId + '\\', \\'DISABLE_INTERNET\\')">Internet OFF</button>' +
          '<button class="sec" onclick="sendCmd(\\'' + d.deviceId + '\\', \\'COLLECT_DEVICE_INFO\\')">Refresh Info</button>' +
          '</div>' +
          '<div class="muted" style="margin-top:10px;">SMS: <code>LG LOC ON ' + smsPin + '</code> &nbsp; <code>LG LOC OFF ' + smsPin + '</code> &nbsp; <code>LG NET ON ' + smsPin + '</code> &nbsp; <code>LG NET OFF ' + smsPin + '</code> &nbsp; <code>LG INFO ' + smsPin + '</code></div>' +
          '</div>';
      }).join('');
    }

    async function sendCmd(id, type) {
      const res = await fetch('/api/devices/' + encodeURIComponent(id) + '/command', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
        body: JSON.stringify({ type })
      });
      const data = await res.json();
      showToast(data.deliveredViaWs ? ('Command ' + type + ' delivered live!') : ('Device offline. Queued! Or send SMS: ' + data.smsFallbackCommand));
      loadDevices();
    }

    if (token) showDash();
  </script>
</body>
</html>`;
