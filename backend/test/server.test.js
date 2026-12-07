import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import WebSocket from 'ws';
import { createLocateGuardServer } from '../src/server.js';

function startTestServer() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'locateguard-test-'));
  const dataFile = path.join(tmpDir, 'store.json');
  const { server, config } = createLocateGuardServer({
    port: 0,
    dataFile,
    adminUsername: 'admin',
    adminPassword: 'TestPassword!2026',
    smsCommandPin: '991122',
    tokenSecret: 'test-secret'
  });

  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${port}`,
        wsUrl: `ws://127.0.0.1:${port}/ws`,
        config,
        close: () =>
          new Promise((done) => {
            server.close(() => {
              fs.rmSync(tmpDir, { recursive: true, force: true });
              done();
            });
          })
      });
    });
  });
}

test('Single admin login rejects bad credentials and accepts valid credentials', async () => {
  const srv = await startTestServer();
  try {
    const bad = await fetch(`${srv.baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'wrong' })
    });
    assert.equal(bad.status, 401);

    const unauth = await fetch(`${srv.baseUrl}/api/devices`);
    assert.equal(unauth.status, 401);

    const good = await fetch(`${srv.baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'TestPassword!2026' })
    });
    assert.equal(good.status, 200);
    const body = await good.json();
    assert.ok(body.token);
    assert.equal(body.admin.username, 'admin');
    assert.equal(body.smsPin, '991122');
  } finally {
    await srv.close();
  }
});

test('Device B remote locate, Location OFF, Internet ON/OFF, and basic device details work end-to-end', async () => {
  const srv = await startTestServer();
  try {
    const loginRes = await fetch(`${srv.baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'TestPassword!2026' })
    });
    const { token } = await loginRes.json();

    const regRes = await fetch(`${srv.baseUrl}/api/devices/register`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`
      },
      body: JSON.stringify({
        deviceId: 'pixel-lost-01',
        name: 'My Lost Phone',
        model: 'Pixel 7',
        phoneNumber: '+919876543210',
        androidVersion: '15',
        sdkInt: 35,
        carrier: 'Airtel',
        networkType: 'WIFI',
        hasWriteSecureSettings: true,
        locationEnabled: false,
        wifiEnabled: true,
        mobileDataEnabled: false,
        batteryLevel: 76,
        storageFreeGb: 45.5,
        storageTotalGb: 128.0,
        ramFreeMb: 3100,
        ramTotalMb: 8192
      })
    });
    assert.equal(regRes.status, 200);

    const trackerWs = new WebSocket(
      `${srv.wsUrl}?role=tracker&deviceId=pixel-lost-01&token=${encodeURIComponent(token)}`
    );
    await new Promise((resolve) => trackerWs.once('open', resolve));

    const receivedCommands = [];
    trackerWs.on('message', (raw) => {
      const parsed = JSON.parse(raw.toString('utf8'));
      if (parsed.event === 'command') receivedCommands.push(parsed.data);
    });

    // 1. Turn Location ON
    const locateRes = await fetch(`${srv.baseUrl}/api/devices/pixel-lost-01/locate`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ enableWifi: true })
    });
    const locateBody = await locateRes.json();
    assert.equal(locateBody.deliveredViaWs, true);
    assert.equal(locateBody.smsFallbackCommand, 'LG LOC ON 991122');

    await new Promise((r) => setTimeout(r, 40));
    assert.equal(receivedCommands[0].type, 'ENABLE_LOCATION_AND_REPORT');

    trackerWs.send(
      JSON.stringify({
        event: 'location_report',
        data: {
          latitude: 10.7905,
          longitude: 78.7047,
          accuracy: 8.5,
          locationEnabled: true,
          source: 'internet'
        }
      })
    );

    // 2. Turn Location OFF
    const locOffRes = await fetch(`${srv.baseUrl}/api/devices/pixel-lost-01/command`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ type: 'DISABLE_LOCATION' })
    });
    const locOffBody = await locOffRes.json();
    assert.equal(locOffBody.smsFallbackCommand, 'LG LOC OFF 991122');

    // 3. Turn Internet ON & OFF
    const netOnRes = await fetch(`${srv.baseUrl}/api/devices/pixel-lost-01/command`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ type: 'ENABLE_INTERNET' })
    });
    assert.equal((await netOnRes.json()).smsFallbackCommand, 'LG NET ON 991122');

    const netOffRes = await fetch(`${srv.baseUrl}/api/devices/pixel-lost-01/command`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
      body: JSON.stringify({ type: 'DISABLE_INTERNET' })
    });
    assert.equal((await netOffRes.json()).smsFallbackCommand, 'LG NET OFF 991122');

    await new Promise((r) => setTimeout(r, 60));
    assert.deepEqual(
      receivedCommands.map((c) => c.type),
      ['ENABLE_LOCATION_AND_REPORT', 'DISABLE_LOCATION', 'ENABLE_INTERNET', 'DISABLE_INTERNET']
    );

    const listRes = await fetch(`${srv.baseUrl}/api/devices`, {
      headers: { Authorization: `Bearer ${token}` }
    });
    const { devices } = await listRes.json();
    assert.equal(devices[0].androidVersion, '15');
    assert.equal(devices[0].carrier, 'Airtel');
    assert.equal(devices[0].ramTotalMb, 8192);
    assert.equal(devices[0].lastLocation.latitude, 10.7905);

    trackerWs.close();
  } finally {
    await srv.close();
  }
});

test('Offline device receives queued pending command when polling or reconnecting', async () => {
  const srv = await startTestServer();
  try {
    const loginRes = await fetch(`${srv.baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'TestPassword!2026' })
    });
    const { token } = await loginRes.json();

    await fetch(`${srv.baseUrl}/api/devices/register`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`
      },
      body: JSON.stringify({ deviceId: 'offline-01', name: 'Offline Phone' })
    });

    const locateRes = await fetch(`${srv.baseUrl}/api/devices/offline-01/locate`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`
      },
      body: JSON.stringify({})
    });
    const locateBody = await locateRes.json();
    assert.equal(locateBody.deliveredViaWs, false);

    const pendingRes = await fetch(`${srv.baseUrl}/api/devices/offline-01/commands/pending`, {
      headers: { Authorization: `Bearer ${token}` }
    });
    const { commands } = await pendingRes.json();
    assert.equal(commands.length, 1);
    assert.equal(commands[0].commandId, locateBody.command.commandId);
  } finally {
    await srv.close();
  }
});
