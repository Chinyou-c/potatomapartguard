'use strict';

const { lstatSync, unlinkSync } = require('node:fs');
const { createServer, connect } = require('node:net');

const path = '/relay/backend.sock';
process.umask(0o177);
try {
  if (!lstatSync(path).isSocket()) throw new Error('Unexpected file at ' + path);
  unlinkSync(path);
} catch (error) {
  if (error.code !== 'ENOENT') throw error;
}

const server = createServer(client => {
  const upstream = connect({ host: '127.0.0.1', port: 18722 });
  client.once('error', () => upstream.destroy());
  upstream.once('error', () => client.destroy());
  client.once('close', () => upstream.destroy());
  upstream.once('close', () => client.destroy());
  client.pipe(upstream);
  upstream.pipe(client);
});
server.listen(path);
for (const signal of ['SIGTERM', 'SIGINT']) process.on(signal, () => server.close());
