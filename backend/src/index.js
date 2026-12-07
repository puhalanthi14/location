import { createLocateGuardServer } from './server.js';

const { server, config } = createLocateGuardServer();

server.listen(config.port, '0.0.0.0', () => {
  console.log(`LocateGuard Backend running on http://0.0.0.0:${config.port}`);
  console.log(`Single Admin Username : ${config.adminUsername}`);
  if (config.generatedDevCredentials) {
    console.log(`Dev Session Password  : ${config.adminPassword}`);
    console.log(`Dev Session SMS PIN   : ${config.smsCommandPin}`);
    console.log('(Tip: create backend/.env to keep your own fixed password and PIN locally)');
  } else if (process.env.NODE_ENV !== 'production') {
    console.log('Loaded Admin credentials from environment / backend/.env');
  } else {
    console.log('Production mode: using ADMIN_PASSWORD & SMS_COMMAND_PIN from environment');
  }
});
