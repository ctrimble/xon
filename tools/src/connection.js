/** Carries the Language Server Protocol's messages over a pair of streams. */
import { Refusal, Server } from './server.js';

const METHOD_NOT_FOUND = -32601;
const NOT_INITIALIZED = -32002;
const INVALID_REQUEST = -32600;
const INTERNAL_ERROR = -32603;

/** Serves until the client says exit or goes away, and then calls `exit` with a status. */
export function serve(input, output, version, exit) {
  const write = (message) => {
    const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', ...message }), 'utf8');
    output.write(`Content-Length: ${body.length}\r\n\r\n`);
    output.write(body);
  };
  const server = new Server((method, params) => write({ method, params }), version);
  let initialized = false;

  const receive = ({ id, method, params }) => {
    if (method === 'exit') {
      exit(server.stopping ? 0 : 1);
      return;
    }
    if (id === undefined) {
      if (!initialized) return;
      try {
        server.notifications[method]?.(params);
      } catch (e) {
        write({ method: 'window/logMessage', params: { type: 1, message: e.stack } });
      }
      return;
    }
    if (method === undefined) return; // An answer, and this server asks nothing.
    try {
      if (server.stopping) throw new Refusal('The server is shutting down', INVALID_REQUEST);
      if (!initialized && method !== 'initialize') {
        throw new Refusal('The server is not initialized', NOT_INITIALIZED);
      }
      const answer = server.requests[method];
      if (!answer) throw new Refusal(`No such method: ${method}`, METHOD_NOT_FOUND);
      const result = answer(params);
      initialized = true;
      write({ id, result });
    } catch (e) {
      const code = e instanceof Refusal ? e.code : INTERNAL_ERROR;
      write({ id, error: { code, message: e instanceof Refusal ? e.message : e.stack } });
    }
  };

  let waiting = Buffer.alloc(0);
  input.on('data', (chunk) => {
    waiting = Buffer.concat([waiting, chunk]);
    while (true) {
      const headerEnd = waiting.indexOf('\r\n\r\n');
      if (headerEnd < 0) return;
      const length = /^content-length: *(\d+)/im.exec(waiting.toString('latin1', 0, headerEnd));
      if (!length) {
        exit(1); // There is no telling where the next message starts.
        return;
      }
      const end = headerEnd + 4 + Number(length[1]);
      if (waiting.length < end) return;
      const body = waiting.toString('utf8', headerEnd + 4, end);
      waiting = waiting.subarray(end);
      let message;
      try {
        message = JSON.parse(body);
      } catch (e) {
        write({ id: null, error: { code: -32700, message: e.message } });
        continue;
      }
      receive(message);
    }
  });
  input.on('end', () => exit(server.stopping ? 0 : 1));
}
