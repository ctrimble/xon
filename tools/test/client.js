/** Starts the language server as an editor does, as a process of its own, and talks to it. */
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const SERVER = fileURLToPath(new URL('../bin/xon-language-server.js', import.meta.url));

export class Client {
  constructor(command = [process.execPath, SERVER, '--stdio']) {
    this.process = spawn(command[0], command.slice(1), { stdio: ['pipe', 'pipe', 'inherit'] });
    this.exited = new Promise((resolve) => this.process.on('exit', resolve));
    this.id = 0;
    this.answers = new Map();
    this.notifications = [];
    this.watchers = [];
    let waiting = Buffer.alloc(0);
    this.process.stdout.on('data', (chunk) => {
      waiting = Buffer.concat([waiting, chunk]);
      while (true) {
        const end = waiting.indexOf('\r\n\r\n');
        if (end < 0) return;
        const length = Number(/Content-Length: (\d+)/.exec(waiting.toString('utf8', 0, end))[1]);
        if (waiting.length < end + 4 + length) return;
        this.receive(JSON.parse(waiting.toString('utf8', end + 4, end + 4 + length)));
        waiting = waiting.subarray(end + 4 + length);
      }
    });
  }

  receive(message) {
    if (message.id !== undefined) {
      const { resolve, reject } = this.answers.get(message.id);
      this.answers.delete(message.id);
      if (message.error) reject(Object.assign(new Error(message.error.message), message.error));
      else resolve(message.result);
      return;
    }
    this.notifications.push(message);
    this.watchers = this.watchers.filter((watch) => !watch(message));
  }

  write(message, split = false) {
    const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', ...message }));
    const whole = Buffer.concat([Buffer.from(`Content-Length: ${body.length}\r\n\r\n`), body]);
    if (!split) this.process.stdin.write(whole);
    else for (const byte of whole) this.process.stdin.write(Buffer.from([byte]));
  }

  request(method, params, split) {
    const id = ++this.id;
    this.write({ id, method, params }, split);
    return new Promise((resolve, reject) => this.answers.set(id, { resolve, reject }));
  }

  notify(method, params) {
    this.write({ method, params });
  }

  /** The next notification that has this method and passes the test. */
  next(method, test = () => true) {
    return new Promise((resolve) => this.watchers.push((message) => {
      if (message.method !== method || !test(message.params)) return false;
      resolve(message.params);
      return true;
    }));
  }

  async start(capabilities = {}, initializationOptions = undefined) {
    const result = await this.request('initialize', { processId: null, rootUri: null, capabilities, initializationOptions });
    this.notify('initialized', {});
    return result;
  }

  /** Opens a text and gives what the server finds in it. */
  async open(uri, text) {
    const found = this.next('textDocument/publishDiagnostics', (p) => p.uri === uri);
    this.notify('textDocument/didOpen', { textDocument: { uri, languageId: 'xon', version: 1, text } });
    return (await found).diagnostics;
  }

  async change(uri, text, version) {
    const found = this.next('textDocument/publishDiagnostics', (p) => p.uri === uri && p.version === version);
    this.notify('textDocument/didChange', { textDocument: { uri, version }, contentChanges: [{ text }] });
    return (await found).diagnostics;
  }

  async stop() {
    await this.request('shutdown', null);
    this.notify('exit');
    return this.exited;
  }
}

/** The text after a list of LSP edits. */
export function edited(text, edits) {
  const lines = text.split(/(?<=\n)/);
  const offset = ({ line, character }) =>
    lines.slice(0, line).reduce((n, l) => n + l.length, 0) + character;
  return [...edits].sort((a, b) => offset(b.range.start) - offset(a.range.start))
    .reduce((s, e) => s.slice(0, offset(e.range.start)) + e.newText + s.slice(offset(e.range.end)), text);
}
