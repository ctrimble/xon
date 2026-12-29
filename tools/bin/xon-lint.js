#!/usr/bin/env node
/** Checks XON files from the command line, for a build or a commit hook. */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { configurationFor, lint, RULES } from '../src/lint.js';
import { Lines } from '../src/parse.js';

const USAGE = `usage: xon-lint [--strict] [--off=RULE,...] FILE|FOLDER|- ...

Checks XON files, and every .xon file in a folder. With - it reads standard input.

--strict     fail on warnings too
--off=       leave these rules out

rules:       ${Object.keys(RULES).join(', ')}
settings:    the nearest .xonlint.json at or above each file, such as
             { "rules": { "unused-prefix": "off", "missing-space": "error" } }

exit status: 0 nothing wrong, 1 something is, 2 a file or a setting can't be read
`;

const args = process.argv.slice(2);
const options = args.filter((a) => a.startsWith('--'));
const paths = args.filter((a) => !a.startsWith('--'));
const off = options.filter((o) => o.startsWith('--off=')).flatMap((o) => o.slice(6).split(','));
const strict = options.includes('--strict');

if (options.includes('--help')) {
  process.stdout.write(USAGE);
  process.exit(0);
}
const unknown = options.find((o) => o !== '--strict' && !o.startsWith('--off='))
  ?? off.find((rule) => !(rule in RULES));
if (unknown !== undefined || paths.length === 0) {
  if (unknown !== undefined) process.stderr.write(`xon-lint doesn't know '${unknown}'\n\n`);
  process.stderr.write(USAGE);
  process.exit(2);
}

const counts = { error: 0, warning: 0, info: 0 };
let unreadable = 0;
let files = 0;

for (const path of paths) {
  try {
    if (path === '-' || !statSync(path).isDirectory()) check(path);
    else for (const file of xonFiles(path)) check(file);
  } catch (e) {
    unreadable++;
    process.stderr.write(`${e.message}\n`);
  }
}

if (counts.error + counts.warning + counts.info > 0) {
  const parts = Object.entries(counts).filter(([, n]) => n > 0)
    .map(([kind, n]) => (kind === 'info' ? `${n} info` : `${n} ${kind}${n === 1 ? '' : 's'}`));
  process.stderr.write(`${parts.join(', ')} in ${files} file${files === 1 ? '' : 's'}\n`);
}
process.exitCode = unreadable > 0 ? 2 : counts.error + (strict ? counts.warning : 0) > 0 ? 1 : 0;

function* xonFiles(folder) {
  for (const entry of readdirSync(folder, { withFileTypes: true })) {
    if (entry.name.startsWith('.') || entry.name === 'node_modules') continue;
    const path = join(folder, entry.name);
    if (entry.isDirectory()) yield* xonFiles(path);
    else if (entry.name.endsWith('.xon')) yield path;
  }
}

function check(path) {
  const shown = path === '-' ? 'input' : path;
  const bytes = readFileSync(path === '-' ? 0 : path);
  const { rules } = configurationFor(path === '-' ? '.' : dirname(path));
  files++;
  const { text, badByte } = decoded(bytes);
  const lines = new Lines(text);
  const found = lint(text, { ...rules, ...Object.fromEntries(off.map((rule) => [rule, 'off'])) });
  if (badByte >= 0) {
    found.unshift({ severity: 'error', start: badByte, rule: null,
      message: 'the bytes here are not valid UTF-8' });
  }
  for (const { rule, severity, message, start } of found) {
    counts[severity]++;
    const { line, column } = lines.at(start);
    const bom = line === 0 && text[0] === '\ufeff' ? 1 : 0;
    process.stdout.write(`${shown}:${line + 1}:${column + 1 - bom}: ${severity}: ${message}`
      + `${rule ? ` [${rule}]` : ''}\n`);
  }
}

/** The text, and where in it the first byte is that isn't UTF-8, or -1. */
function decoded(bytes) {
  const decoder = (fatal) => new TextDecoder('utf-8', { fatal, ignoreBOM: true });
  try {
    return { text: decoder(true).decode(bytes), badByte: -1 };
  } catch {
    const text = decoder(false).decode(bytes);
    // Written back, the text differs from the file from the first replaced byte on.
    const again = Buffer.from(text, 'utf8');
    let i = 0;
    while (again[i] === bytes[i]) i++;
    let at = decoder(false).decode(again.subarray(0, i)).length;
    while (at > 0 && text[at - 1] === '\ufffd' && text[at] !== '\ufffd') at--;
    return { text, badByte: text.indexOf('\ufffd', Math.max(0, at - 1)) };
  }
}
