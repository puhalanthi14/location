import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

export class DeviceStore {
  constructor(filePath) {
    this.filePath = filePath;
    this.state = {
      devices: {},
      commands: []
    };
    this._load();
  }

  _load() {
    try {
      if (fs.existsSync(this.filePath)) {
        const raw = fs.readFileSync(this.filePath, 'utf8');
        const parsed = JSON.parse(raw);
        if (parsed && typeof parsed === 'object') {
          this.state.devices = parsed.devices || {};
          this.state.commands = Array.isArray(parsed.commands) ? parsed.commands : [];
        }
      }
    } catch {
      this.state = { devices: {}, commands: [] };
    }
  }

  _save() {
    const dir = path.dirname(this.filePath);
    fs.mkdirSync(dir, { recursive: true });
    const tmp = `${this.filePath}.tmp`;
    fs.writeFileSync(tmp, JSON.stringify(this.state, null, 2), 'utf8');
    fs.renameSync(tmp, this.filePath);
  }

  upsertDevice(payload) {
    const now = Date.now();
    const id = String(payload.deviceId || '').trim();
    if (!id) throw new Error('deviceId is required');

    const prev = this.state.devices[id] || {
      deviceId: id,
      createdAt: now,
      locationHistory: []
    };

    const updated = {
      ...prev,
      deviceId: id,
      name: payload.name ?? prev.name ?? 'My Android Phone',
      model: payload.model ?? prev.model ?? 'Unknown',
      phoneNumber: payload.phoneNumber ?? prev.phoneNumber ?? '',
      androidVersion: payload.androidVersion ?? prev.androidVersion ?? 'Unknown',
      sdkInt: payload.sdkInt ?? prev.sdkInt ?? null,
      carrier: payload.carrier ?? prev.carrier ?? 'Unknown',
      networkType: payload.networkType ?? prev.networkType ?? 'NONE',
      hasDeviceOwner: Boolean(payload.hasDeviceOwner ?? prev.hasDeviceOwner),
      hasWriteSecureSettings: Boolean(
        payload.hasWriteSecureSettings ?? prev.hasWriteSecureSettings
      ),
      locationEnabled:
        payload.locationEnabled !== undefined
          ? Boolean(payload.locationEnabled)
          : Boolean(prev.locationEnabled),
      wifiEnabled:
        payload.wifiEnabled !== undefined ? Boolean(payload.wifiEnabled) : Boolean(prev.wifiEnabled),
      mobileDataEnabled:
        payload.mobileDataEnabled !== undefined
          ? Boolean(payload.mobileDataEnabled)
          : Boolean(prev.mobileDataEnabled),
      batteryLevel: payload.batteryLevel ?? prev.batteryLevel ?? null,
      isCharging:
        payload.isCharging !== undefined ? Boolean(payload.isCharging) : Boolean(prev.isCharging),
      storageFreeGb: payload.storageFreeGb ?? prev.storageFreeGb ?? null,
      storageTotalGb: payload.storageTotalGb ?? prev.storageTotalGb ?? null,
      ramFreeMb: payload.ramFreeMb ?? prev.ramFreeMb ?? null,
      ramTotalMb: payload.ramTotalMb ?? prev.ramTotalMb ?? null,
      lastStatusNote: payload.lastStatusNote ?? prev.lastStatusNote ?? '',
      lastSeen: now
    };

    this.state.devices[id] = updated;
    this._save();
    return updated;
  }

  getDevice(deviceId) {
    return this.state.devices[deviceId] || null;
  }

  listDevices() {
    return Object.values(this.state.devices).sort((a, b) => (b.lastSeen || 0) - (a.lastSeen || 0));
  }

  enqueueCommand(deviceId, type, payload = {}) {
    const cmd = {
      commandId: crypto.randomUUID(),
      deviceId,
      type,
      payload,
      status: 'pending',
      createdAt: Date.now(),
      ackedAt: null,
      result: null
    };
    this.state.commands.push(cmd);
    if (this.state.commands.length > 200) {
      this.state.commands = this.state.commands.slice(-200);
    }
    this._save();
    return cmd;
  }

  getPendingCommands(deviceId) {
    return this.state.commands.filter(
      (c) => c.deviceId === deviceId && c.status === 'pending'
    );
  }

  ackCommand(deviceId, commandId, result = {}) {
    const cmd = this.state.commands.find(
      (c) => c.commandId === commandId && c.deviceId === deviceId
    );
    if (!cmd) return null;
    cmd.status = 'acked';
    cmd.ackedAt = Date.now();
    cmd.result = result;
    this._save();
    return cmd;
  }

  recordLocation(deviceId, loc) {
    const now = Date.now();
    const device =
      this.state.devices[deviceId] ||
      this.upsertDevice({ deviceId, name: loc.deviceName || 'Registered Device' });

    const entry = {
      latitude: Number(loc.latitude),
      longitude: Number(loc.longitude),
      accuracy: loc.accuracy !== undefined ? Number(loc.accuracy) : null,
      provider: loc.provider || 'gps',
      source: loc.source || 'internet',
      timestamp: loc.timestamp || now,
      mapsUrl: `https://maps.google.com/?q=${Number(loc.latitude)},${Number(loc.longitude)}`
    };

    device.lastLocation = entry;
    device.locationEnabled =
      loc.locationEnabled !== undefined ? Boolean(loc.locationEnabled) : true;
    if (loc.wifiEnabled !== undefined) device.wifiEnabled = Boolean(loc.wifiEnabled);
    if (loc.mobileDataEnabled !== undefined) {
      device.mobileDataEnabled = Boolean(loc.mobileDataEnabled);
    }
    if (loc.networkType !== undefined) device.networkType = loc.networkType;
    if (loc.batteryLevel !== undefined) device.batteryLevel = loc.batteryLevel;
    if (loc.isCharging !== undefined) device.isCharging = Boolean(loc.isCharging);
    if (loc.lastStatusNote !== undefined) device.lastStatusNote = loc.lastStatusNote;
    device.lastSeen = now;

    device.locationHistory = [entry, ...(device.locationHistory || [])].slice(0, 25);
    this.state.devices[deviceId] = device;
    this._save();
    return { device, location: entry };
  }
}
