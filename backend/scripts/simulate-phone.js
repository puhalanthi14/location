import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import WebSocket from 'ws';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const envPath = path.resolve(__dirname, '..', '.env');
if (fs.existsSync(envPath) && typeof process.loadEnvFile === 'function') {
  try {
    process.loadEnvFile(envPath);
  } catch {
    // Ignore if already loaded
  }
}

const SERVER_URL = process.env.SERVER_URL || 'http://127.0.0.1:3000';
const USERNAME = process.env.ADMIN_USERNAME || 'admin';
const PASSWORD = process.env.ADMIN_PASSWORD || process.argv[2] || '';
const DEVICE_ID = process.env.SIM_DEVICE_ID || 'sim-phone-01';

if (!PASSWORD) {
  console.error('Pass ADMIN_PASSWORD via backend/.env, environment variable, or CLI arg: npm run sim -- <PASSWORD>');
  process.exit(1);
}

async function main() {
  console.log(`Logging in to ${SERVER_URL} as ${USERNAME}...`);
  const loginRes = await fetch(`${SERVER_URL}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: USERNAME, password: PASSWORD })
  });
  if (!loginRes.ok) {
    throw new Error(`Login failed (${loginRes.status}): ${await loginRes.text()}`);
  }
  const { token, smsPin } = await loginRes.json();
  console.log(`Authenticated! SMS PIN: ${smsPin}`);

  const state = {
    deviceId: DEVICE_ID,
    name: 'Simulated Android Phone',
    model: 'Pixel 8 (Sim)',
    phoneNumber: '+919876543210',
    androidVersion: '15',
    sdkInt: 35,
    carrier: 'Jio 5G',
    networkType: 'WIFI',
    hasWriteSecureSettings: true,
    hasDeviceOwner: true,
    locationEnabled: false,
    wifiEnabled: true,
    mobileDataEnabled: false,
    batteryLevel: 84,
    isCharging: false,
    storageFreeGb: 74.2,
    storageTotalGb: 128.0,
    ramFreeMb: 3420,
    ramTotalMb: 8192,
    lastStatusNote: 'Simulator standby'
  };

  async function registerState() {
    await fetch(`${SERVER_URL}/api/devices/register`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`
      },
      body: JSON.stringify(state)
    });
  }

  await registerState();

  const wsUrl = SERVER_URL.replace(/^http/, 'ws') +
    `/ws?role=tracker&deviceId=${encodeURIComponent(DEVICE_ID)}&token=${encodeURIComponent(token)}`;
  const ws = new WebSocket(wsUrl);

  ws.on('open', () => {
    console.log(`[SIM DEVICE] Connected as "${DEVICE_ID}" (Location=OFF, WiFi=ON, Android 15).`);
    console.log(`[SIM DEVICE] Open ${SERVER_URL} in your browser to test Location ON/OFF & Internet ON/OFF!`);
  });

  ws.on('message', async (raw) => {
    const msg = JSON.parse(raw.toString('utf8'));
    if (msg.event !== 'command' || !msg.data) return;

    const { commandId, type } = msg.data;
    console.log(`[SIM DEVICE] Received command: ${type} (${commandId})`);

    if (type === 'ENABLE_LOCATION_AND_REPORT') {
      state.locationEnabled = true;
      state.lastStatusNote = 'Location turned ON via Device Owner';
      ws.send(JSON.stringify({
        event: 'command_ack',
        data: { commandId, result: { locationTurnedOn: true, methodUsed: 'DEVICE_OWNER' } }
      }));

      setTimeout(() => {
        const lat = 10.7905 + (Math.random() - 0.5) * 0.002;
        const lng = 78.7047 + (Math.random() - 0.5) * 0.002;
        console.log(`[SIM DEVICE] Sending GPS fix: ${lat.toFixed(6)}, ${lng.toFixed(6)}`);
        ws.send(JSON.stringify({
          event: 'location_report',
          data: {
            latitude: lat,
            longitude: lng,
            accuracy: 6.2,
            provider: 'gps',
            source: 'internet',
            locationEnabled: true,
            wifiEnabled: state.wifiEnabled,
            mobileDataEnabled: state.mobileDataEnabled,
            networkType: state.networkType,
            batteryLevel: state.batteryLevel,
            isCharging: state.isCharging,
            lastStatusNote: state.lastStatusNote
          }
        }));
      }, 450);
    } else if (type === 'DISABLE_LOCATION') {
      state.locationEnabled = false;
      state.lastStatusNote = 'Location turned OFF remotely';
      ws.send(JSON.stringify({
        event: 'command_ack',
        data: { commandId, result: { locationTurnedOn: false, methodUsed: 'DEVICE_OWNER' } }
      }));
      ws.send(JSON.stringify({ event: 'heartbeat', data: state }));
    } else if (type === 'ENABLE_INTERNET') {
      state.wifiEnabled = true;
      state.networkType = 'WIFI';
      state.lastStatusNote = 'Wi-Fi turned ON';
      ws.send(JSON.stringify({
        event: 'command_ack',
        data: { commandId, result: { wifiEnabledNow: true, methodUsed: 'DEVICE_OWNER_WIFI' } }
      }));
      ws.send(JSON.stringify({ event: 'heartbeat', data: state }));
    } else if (type === 'DISABLE_INTERNET') {
      state.wifiEnabled = false;
      state.networkType = state.mobileDataEnabled ? 'CELLULAR' : 'NONE';
      state.lastStatusNote = 'Wi-Fi turned OFF';
      ws.send(JSON.stringify({
        event: 'command_ack',
        data: { commandId, result: { wifiEnabledNow: false, methodUsed: 'DEVICE_OWNER_WIFI' } }
      }));
      ws.send(JSON.stringify({ event: 'heartbeat', data: state }));
    } else if (type === 'COLLECT_DEVICE_INFO') {
      state.lastStatusNote = 'Basic device details refreshed';
      ws.send(JSON.stringify({
        event: 'command_ack',
        data: { commandId, result: { methodUsed: 'DEVICE_INFO' } }
      }));
      ws.send(JSON.stringify({ event: 'heartbeat', data: state }));
    }
  });
}

main().catch((err) => {
  console.error('Simulator error:', err.message);
  process.exit(1);
});
